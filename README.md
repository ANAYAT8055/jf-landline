# TailLine

**Use your JioFiber / JioAirFiber landline anywhere—inside or outside your home network—from a single Android app.**

TailLine is a customized fork of [jf-landline](https://github.com/arnab8820/jf-landline) featuring an **embedded Tailscale VPN engine**, **Material 3 Dynamic Color UI**, and full **Android Stock Dialer integration**.

---

## Key Features

* **Single-App Remote Calling (Embedded Tailscale):** Powered by an embedded Go Tailscale (`tsnet`) engine inside a scoped Android `VpnService`—no need to run two separate apps when you leave home Wi-Fi.
* **App- & Subnet-Scoped Tunnel:** Uses `addAllowedApplication()` to route **only TailLine's traffic** for `100.64.0.0/10` and your home router subnets (`192.168.31.0/24`, `192.168.29.0/24`). Banking, UPI, browsers, and streaming stay on regular mobile data.
* **Simple Browser Sign-In:** Toggle **Call Outside Home Wi-Fi** on and sign in with your Tailscale account in your phone's browser—no manual auth keys required.
* **Tailscale-First Auto-Start:** Automatically starts the Tailscale tunnel before SIP registration on app launch and device reboot when enabled.
* **Native Stock Dialer Integration:** Registers a **TailLine** `PhoneAccount` via Android Telecom so you can place and receive landline calls straight from Google Phone / your stock dialer.
* **Material 3 Expressive & Material You:** Wallpaper-based dynamic Light/Dark theming and a 3-layer adaptive monochrome launcher icon.
* **Side-by-Side Installation:** Uses an independent package ID (`com.anayat.tailline`) so it can live alongside `jf-landline`.
* **Modern Android Ready:** Built for `arm64-v8a` with 16 KB page-size alignment and Android 14–16 foreground service compatibility.

---

## Requirements

* Android 8.0+ (`arm64-v8a` device)
* A JioFiber or JioAirFiber router with active landline VoIP
* For calling **outside home Wi-Fi**: a Tailscale subnet router on your home network advertising your router subnet (e.g., `192.168.31.0/24` or `192.168.29.0/24`) and approved in the Tailscale Admin Console

---

## Quick Setup

1. Download the latest `tailline-v*.apk` from [**Releases**](../../releases/latest) and install it (tap **Install anyway** if Play Protect flags the self-signed APK).
2. Open **TailLine** and grant the requested Phone, Microphone, and Notification permissions.
3. Tap **Open Android Calling Accounts** and enable **TailLine** so it appears in your stock dialer.
4. For remote calling outside home Wi-Fi:
   * Disconnect any other active VPN app first (Android allows one active VPN at a time).
   * Toggle **Call Outside Home Wi-Fi** ON and accept Android's VPN prompt.
   * Sign in to your Tailscale account when your browser opens.
   * *(Recommended)* Open **App info → TailLine → Battery → Unrestricted** so background calls and reboot auto-start stay reliable.

---

## Build Architecture

* **SIP / VoIP Engine:** Native PJSIP (`libpjsua2.so`, AMR-NB) + Android `ConnectionService`
* **Embedded VPN Bridge:** Go `tailscale.com/tsnet` + pure-Go `gVisor` TUN forwarder compiled via `gomobile` (`tailscale-go/`) into `tailline-ts.aar`
* **CI/CD:** Automated GitHub Actions workflow compiling both the Go `.aar` (NDK r27, 16 KB aligned) and signed release APK

---

## Credits & License

Forked from [jf-landline](https://github.com/arnab8820/jf-landline) and released under the **MIT License**.
