package tailline

import (
	"context"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
	"gvisor.dev/gvisor/pkg/waiter"
	"tailscale.com/client/local"
	"tailscale.com/ipn"
	"tailscale.com/net/netmon"
	"tailscale.com/tsnet"
)

// StateCallback delivers lifecycle events back to Android.
type StateCallback interface {
	OnStateChanged(state string, detail string)
	OnAuthUrl(url string)
	OnConnected(ip string)
	OnError(message string)
}

var (
	androidIfacesMu   sync.RWMutex
	androidIfacesSpec string
)

func init() {
	netmon.RegisterInterfaceGetter(getAndroidInterfaces)
}

func getAndroidInterfaces() ([]netmon.Interface, error) {
	androidIfacesMu.RLock()
	spec := androidIfacesSpec
	androidIfacesMu.RUnlock()

	var out []netmon.Interface
	for _, entry := range strings.Split(spec, ";") {
		entry = strings.TrimSpace(entry)
		if entry == "" {
			continue
		}
		parts := strings.Split(entry, "|")
		if len(parts) < 5 {
			continue
		}
		name := parts[0]
		idx, _ := strconv.Atoi(parts[1])
		mtu, _ := strconv.Atoi(parts[2])
		flagBits, _ := strconv.Atoi(parts[3])
		if idx <= 0 {
			idx = len(out) + 1
		}
		if mtu <= 0 {
			mtu = 1500
		}

		var flags net.Flags
		if flagBits&1 != 0 {
			flags |= net.FlagUp | net.FlagRunning
		}
		if flagBits&2 != 0 {
			flags |= net.FlagLoopback
		}
		if flagBits&4 != 0 {
			flags |= net.FlagPointToPoint
		}
		if flagBits&8 != 0 {
			flags |= net.FlagMulticast | net.FlagBroadcast
		}

		addrs := make([]net.Addr, 0)
		for _, cidr := range strings.Split(parts[4], ",") {
			cidr = strings.TrimSpace(cidr)
			if cidr == "" {
				continue
			}
			ip, ipNet, err := net.ParseCIDR(cidr)
			if err != nil {
				continue
			}
			ipNet.IP = ip
			addrs = append(addrs, ipNet)
		}

		out = append(out, netmon.Interface{
			Interface: &net.Interface{
				Index: idx,
				MTU:   mtu,
				Name:  name,
				Flags: flags,
			},
			AltAddrs: addrs,
		})
	}

	if len(out) > 0 {
		return out, nil
	}

	return []netmon.Interface{
		{
			Interface: &net.Interface{
				Index: 1,
				MTU:   65536,
				Name:  "lo",
				Flags: net.FlagUp | net.FlagLoopback | net.FlagRunning,
			},
			AltAddrs: []net.Addr{
				&net.IPNet{IP: net.IPv4(127, 0, 0, 1), Mask: net.CIDRMask(8, 32)},
			},
		},
		{
			Interface: &net.Interface{
				Index: 2,
				MTU:   1500,
				Name:  "wlan0",
				Flags: net.FlagUp | net.FlagBroadcast | net.FlagMulticast | net.FlagRunning,
			},
			AltAddrs: []net.Addr{
				&net.IPNet{IP: net.IPv4(192, 0, 2, 2), Mask: net.CIDRMask(24, 32)},
			},
		},
	}, nil
}

// Engine wraps an embedded tsnet node and a pure-Go gVisor TUN forwarder.
type Engine struct {
	mu      sync.Mutex
	cb      StateCallback
	srv     *tsnet.Server
	ctx     context.Context
	cancel  context.CancelFunc
	tunFile *os.File
	ipStack *stack.Stack
	linkEP  *channel.Endpoint
	nodeIP  string
}

func NewEngine(cb StateCallback) *Engine {
	return &Engine{cb: cb}
}

// SetInterfaces stores an interface snapshot collected by Android's NetworkInterface API.
func (e *Engine) SetInterfaces(spec string) {
	androidIfacesMu.Lock()
	androidIfacesSpec = spec
	androidIfacesMu.Unlock()
}

func configureAndroidEnv(stateDir string) {
	tmpDir := filepath.Join(stateDir, "tmp")
	logDir := filepath.Join(stateDir, "logs")
	cacheDir := filepath.Join(stateDir, "cache")
	_ = os.MkdirAll(tmpDir, 0700)
	_ = os.MkdirAll(logDir, 0700)
	_ = os.MkdirAll(cacheDir, 0700)

	_ = os.Setenv("HOME", stateDir)
	_ = os.Setenv("XDG_CONFIG_HOME", stateDir)
	_ = os.Setenv("XDG_CACHE_HOME", cacheDir)
	_ = os.Setenv("TMPDIR", tmpDir)
	_ = os.Setenv("TS_LOGS_DIR", logDir)
	if os.Getenv("SSL_CERT_DIR") == "" {
		_ = os.Setenv("SSL_CERT_DIR", "/apex/com.android.conscrypt/cacerts:/system/etc/security/cacerts")
	}
}

func (e *Engine) Start(stateDir string, hostname string) error {
	e.Stop()
	configureAndroidEnv(stateDir)

	e.mu.Lock()
	ctx, cancel := context.WithCancel(context.Background())
	e.ctx = ctx
	e.cancel = cancel

	if hostname == "" {
		hostname = "tailline-android"
	}

	srv := &tsnet.Server{
		Dir:      stateDir,
		Hostname: hostname,
		Logf:     log.Printf,
	}
	e.srv = srv
	e.mu.Unlock()

	if e.cb != nil {
		e.cb.OnStateChanged("Starting", "Booting Tailscale engine...")
	}

	if err := srv.Start(); err != nil {
		e.Stop()
		return err
	}

	lc, err := srv.LocalClient()
	if err != nil {
		e.Stop()
		return err
	}

	if _, err := lc.EditPrefs(ctx, &ipn.MaskedPrefs{
		Prefs: ipn.Prefs{
			RouteAll: true,
		},
		RouteAllSet: true,
	}); err != nil {
		log.Printf("tailline: EditPrefs RouteAll warning: %v", err)
	}

	go e.watchIPNBus(ctx, lc)
	return nil
}

func (e *Engine) watchIPNBus(ctx context.Context, lc *local.Client) {
	watcher, err := lc.WatchIPNBus(ctx, ipn.NotifyInitialState)
	if err != nil {
		if ctx.Err() == nil && e.cb != nil {
			e.cb.OnError("WatchIPNBus failed: " + err.Error())
		}
		return
	}
	defer watcher.Close()

	var lastAuthURL string
	var announcedIP string

	for {
		n, err := watcher.Next()
		if err != nil {
			if ctx.Err() == nil && e.cb != nil {
				e.cb.OnError("Tailscale bus closed: " + err.Error())
			}
			return
		}

		if n.BrowseToURL != nil && *n.BrowseToURL != "" && *n.BrowseToURL != lastAuthURL {
			lastAuthURL = *n.BrowseToURL
			if e.cb != nil {
				e.cb.OnStateChanged("NeedsLogin", "Sign in via browser to connect")
				e.cb.OnAuthUrl(lastAuthURL)
			}
		}

		if n.State != nil {
			stStr := n.State.String()
			if e.cb != nil {
				e.cb.OnStateChanged(stStr, "")
			}
			if *n.State == ipn.Running {
				st, err := lc.Status(ctx)
				if err == nil && st != nil {
					for _, addr := range st.TailscaleIPs {
						if addr.Is4() {
							ipStr := addr.String()
							e.mu.Lock()
							e.nodeIP = ipStr
							e.mu.Unlock()
							if ipStr != announcedIP {
								announcedIP = ipStr
								if e.cb != nil {
									e.cb.OnConnected(ipStr)
								}
							}
							break
						}
					}
				}
			}
		}
	}
}

// AttachTun takes ownership of the detached Android VpnService TUN fd.
func (e *Engine) AttachTun(fd int32) error {
	e.mu.Lock()
	defer e.mu.Unlock()

	if e.srv == nil || e.ctx == nil {
		return fmt.Errorf("engine not started")
	}

	e.detachTunLocked()

	s := stack.New(stack.Options{
		NetworkProtocols: []stack.NetworkProtocolFactory{
			ipv4.NewProtocol,
		},
		TransportProtocols: []stack.TransportProtocolFactory{
			tcp.NewProtocol,
			udp.NewProtocol,
		},
	})

	const nicID tcpip.NICID = 1
	ep := channel.New(512, 1280, "")
	if err := s.CreateNIC(nicID, ep); err != nil {
		return fmt.Errorf("CreateNIC: %v", err)
	}
	if err := s.SetPromiscuousMode(nicID, true); err != nil {
		return fmt.Errorf("SetPromiscuousMode: %v", err)
	}
	if err := s.SetSpoofing(nicID, true); err != nil {
		return fmt.Errorf("SetSpoofing: %v", err)
	}
	s.SetRouteTable([]tcpip.Route{
		{Destination: header.IPv4EmptySubnet, NIC: nicID},
	})

	srv := e.srv
	ctx := e.ctx

	tcpFwd := tcp.NewForwarder(s, 0, 1024, func(r *tcp.ForwarderRequest) {
		id := r.ID()
		dst := net.JoinHostPort(id.LocalAddress.String(), strconv.Itoa(int(id.LocalPort)))

		var wq waiter.Queue
		tep, err := r.CreateEndpoint(&wq)
		if err != nil {
			r.Complete(true)
			return
		}
		r.Complete(false)

		localConn := gonet.NewTCPConn(&wq, tep)
		go func() {
			defer localConn.Close()
			dialCtx, dialCancel := context.WithTimeout(ctx, 15*time.Second)
			remoteConn, derr := srv.Dial(dialCtx, "tcp", dst)
			dialCancel()
			if derr != nil {
				log.Printf("tailline: tcp dial %s failed: %v", dst, derr)
				return
			}
			defer remoteConn.Close()

			done := make(chan struct{}, 2)
			go func() {
				_, _ = io.Copy(remoteConn, localConn)
				done <- struct{}{}
			}()
			go func() {
				_, _ = io.Copy(localConn, remoteConn)
				done <- struct{}{}
			}()
			<-done
		}()
	})
	s.SetTransportProtocolHandler(tcp.ProtocolNumber, tcpFwd.HandlePacket)

	udpFwd := udp.NewForwarder(s, func(r *udp.ForwarderRequest) bool {
		id := r.ID()
		dstStr := net.JoinHostPort(id.LocalAddress.String(), strconv.Itoa(int(id.LocalPort)))
		srcPort := id.RemotePort

		var wq waiter.Queue
		uep, err := r.CreateEndpoint(&wq)
		if err != nil {
			return false
		}
		localConn := gonet.NewUDPConn(&wq, uep)

		go func() {
			defer localConn.Close()
			dstAddr, rerr := net.ResolveUDPAddr("udp4", dstStr)
			if rerr != nil {
				return
			}

			ip4, _ := srv.TailscaleIPs()
			bindHost := ""
			if ip4.IsValid() {
				bindHost = ip4.String()
			}

			pc, lerr := srv.ListenPacket("udp4", fmt.Sprintf("%s:%d", bindHost, srcPort))
			if lerr != nil {
				pc, lerr = srv.ListenPacket("udp4", fmt.Sprintf("%s:0", bindHost))
				if lerr != nil {
					log.Printf("tailline: udp listen failed for %s: %v", dstStr, lerr)
					return
				}
			}
			defer pc.Close()

			done := make(chan struct{}, 2)
			go func() {
				buf := make([]byte, 4096)
				for {
					_ = localConn.SetReadDeadline(time.Now().Add(120 * time.Second))
					n, rerr := localConn.Read(buf)
					if rerr != nil {
						break
					}
					if _, werr := pc.WriteTo(buf[:n], dstAddr); werr != nil {
						break
					}
				}
				done <- struct{}{}
			}()
			go func() {
				buf := make([]byte, 4096)
				for {
					_ = pc.SetReadDeadline(time.Now().Add(120 * time.Second))
					n, _, rerr := pc.ReadFrom(buf)
					if rerr != nil {
						break
					}
					if _, werr := localConn.Write(buf[:n]); werr != nil {
						break
					}
				}
				done <- struct{}{}
			}()
			<-done
		}()
		return true
	})
	s.SetTransportProtocolHandler(udp.ProtocolNumber, udpFwd.HandlePacket)

	tunFile := os.NewFile(uintptr(fd), "tailline-tun")
	e.tunFile = tunFile
	e.ipStack = s
	e.linkEP = ep

	go func() {
		buf := make([]byte, 2048)
		for {
			n, rerr := tunFile.Read(buf)
			if rerr != nil || n <= 0 {
				return
			}
			if n < 20 || (buf[0]>>4) != 4 {
				continue
			}
			pkt := stack.NewPacketBuffer(stack.PacketBufferOptions{
				Payload: buffer.MakeWithData(buf[:n]),
			})
			ep.InjectInbound(header.IPv4ProtocolNumber, pkt)
			pkt.DecRef()
		}
	}()

	go func() {
		for {
			pkt := ep.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			_, werr := tunFile.Write(v.AsSlice())
			v.Release()
			pkt.DecRef()
			if werr != nil {
				return
			}
		}
	}()

	return nil
}

func (e *Engine) detachTunLocked() {
	if e.tunFile != nil {
		_ = e.tunFile.Close()
		e.tunFile = nil
	}
	if e.linkEP != nil {
		e.linkEP.Close()
		e.linkEP = nil
	}
	if e.ipStack != nil {
		e.ipStack.Close()
		e.ipStack = nil
	}
}

func (e *Engine) GetNodeIp() string {
	e.mu.Lock()
	defer e.mu.Unlock()
	return e.nodeIP
}

func (e *Engine) Logout() {
	e.mu.Lock()
	srv := e.srv
	e.mu.Unlock()
	if srv != nil {
		if lc, err := srv.LocalClient(); err == nil {
			ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
			_ = lc.Logout(ctx)
			cancel()
		}
	}
	e.Stop()
}

func (e *Engine) Stop() {
	e.mu.Lock()
	defer e.mu.Unlock()

	if e.cancel != nil {
		e.cancel()
		e.cancel = nil
	}
	e.detachTunLocked()
	if e.srv != nil {
		_ = e.srv.Close()
		e.srv = nil
	}
	e.nodeIP = ""
}
