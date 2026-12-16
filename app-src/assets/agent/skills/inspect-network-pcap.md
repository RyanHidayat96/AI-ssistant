# Network Packet and PCAP Dissection

Use when capturing live Android network traffic, dissecting PCAP packet captures, inspecting protocol headers, or analyzing custom application protocols.

## Core Directives
1. Validate and summarize PCAP capture files via `inspect_dispatch` with `inspect_pcap_capture` to determine link type, snaplen, and total packet count.
2. Parse packet streams and flow summaries with `inspect_packet_capture`.
3. Deeply dissect individual packet fields (Ethernet MAC, IPv4 TTL/protocol, TCP flags/ports, UDP length) via `inspect_packet_fields`.
4. Capture live network traffic on Android network interfaces using `tcpdump` root wrapper.

## Analysis Procedures
- **PCAP Overview**:
  Call `inspect_dispatch` with `{"tool": "inspect_pcap_capture", "target": "<pcap_path>"}` to verify format (`pcap` or `pcapng`) and packet count.
- **Packet Stream Dissection**:
  Call `inspect_dispatch` with `{"tool": "inspect_packet_capture", "target": "<pcap_path>", "options": {"limit": 50}}` to view source/destination IPs, protocols, and port numbers.
- **Deep Header and Payload Inspection**:
  Call `inspect_dispatch` with `{"tool": "inspect_packet_fields", "target": "<pcap_path>", "options": {"index": <packet_index>}}` to inspect Ethernet headers, IP flags, and payload preview.
- **Live Traffic Capture**:
  Execute root `tcpdump` on interface `any` or `wlan0` to capture real-time communication between target app and backend endpoints.

## Evidence Output
Record captured IP endpoints, communication ports, protocol types, and decrypted or cleartext payload snippets in the session evidence ledger.
