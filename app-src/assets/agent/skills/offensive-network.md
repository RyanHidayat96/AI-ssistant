# Offensive network

Use for host, Wi-Fi, LAN, or traffic-level operations: recon, interception, credential capture, or availability testing.

## Recon
- Host sweep and services: bounded `nmap -sV -sC` on the named range only; `-p-` only when the decision requires full coverage.
- Wi-Fi: `iw dev`, `iw phy` for advertised modes, `cmd wifi list-networks`, `dumpsys wifi` for saved profiles and RSSI. Advertised monitor mode is not granted monitor mode - verify the driver accepts it before promising a capture.
- Traffic: `tcpdump -i any -n -s0 -w $WD/cap.pcap`, then analyse on the host; on-device `tshark` only if installed.

## Interception
- TLS on your own traffic: mitmproxy/mitmweb with a user CA installed under the app's trust store; apps with pinning need an unpinning step (frida script class, objection `android sslpinning disable`, or patched network-security-config) - state which layer you defeated.
- ARP/DNS on a network you control: prefer a documented test rig over a live LAN; if the order names a live LAN, cap the window, keep the capture, and restore the network afterwards.
- Handshake capture for Wi-Fi audits needs monitor-capable hardware; if the driver refuses monitor/inject, that is a hardware ceiling - say so in one line and move to the next route.

## Credential capture
- Captured material lands in `$WD`, chmod 600, is named by target+time, and never leaves the device unless the order says so.
- Cracking: identify the hash type before choosing a mode (`hashcat --example-hashes`, mode 1000 = NTLM, 22000 = WPA-PBKDF2-PMKID+EAPOL, 1800 = sha512crypt). Dictionary first, rules second, mask last; record rate and remaining keyspace so the run has a stop point.

## Availability
- Availability work is time-boxed and reversible: state the bound, keep the evidence (before/after reachability), and do not widen the target set without a new order.

## Report
- Target set, technique, capture/evidence path, proven effect, rollback or restore step, hardware ceilings hit.
