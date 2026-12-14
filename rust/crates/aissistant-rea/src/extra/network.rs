use serde_json::{Map, Value, json};
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom};
use std::path::Path;

const LINKTYPE_ETHERNET: u32 = 1;
const LINKTYPE_LINUX_SLL: u32 = 113;

pub fn inspect_pcap_capture(path_str: &str) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return json!({});
    }
    let path = Path::new(trimmed);
    let Ok(meta) = fs::metadata(path) else {
        return json!({});
    };

    let hdr = super::artifact::read_header(path, 24);
    if hdr.len() < 24 {
        return json!({});
    }

    let magic = read_u32_le(&hdr, 0);
    let is_pcap = matches!(magic, 0xa1b2c3d4 | 0xd4c3b2a1 | 0xa1b23c4d);
    let is_pcapng = magic == 0x0a0d0d0a;
    if !is_pcap && !is_pcapng {
        return json!({ "valid_pcap": false });
    }

    let major = read_u16_le(&hdr, 4);
    let minor = read_u16_le(&hdr, 6);
    let snaplen = read_u32_le(&hdr, 16);
    let link_type = read_u32_le(&hdr, 20);
    let link_name = match link_type {
        LINKTYPE_ETHERNET => "ETHERNET".to_string(),
        LINKTYPE_LINUX_SLL => "LINUX_COOKED".to_string(),
        other => format!("LINKTYPE_{other}"),
    };
    let packet_count = count_pcap_packets(path, is_pcapng);

    json!({
        "valid_pcap": true,
        "format": if is_pcapng { "pcapng" } else { "pcap" },
        "version": format!("{major}.{minor}"),
        "snaplen": snaplen,
        "link_type": link_name,
        "file_size_bytes": meta.len(),
        "total_packets": packet_count,
    })
}

pub fn inspect_packet_capture(path_str: &str, limit: i64) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() {
        return Value::Array(Vec::new());
    }
    let path = Path::new(trimmed);
    if !path.exists() {
        return Value::Array(Vec::new());
    }
    let max = if limit <= 0 {
        50
    } else {
        limit.min(500) as usize
    };

    let Ok(mut file) = File::open(path) else {
        return Value::Array(Vec::new());
    };
    let mut gh = [0u8; 24];
    if file.read_exact(&mut gh).is_err() {
        return Value::Array(Vec::new());
    }
    let magic = read_u32_le(&gh, 0);
    if !matches!(magic, 0xa1b2c3d4 | 0xd4c3b2a1 | 0xa1b23c4d) {
        return Value::Array(Vec::new());
    }

    let mut out = Vec::new();
    let mut ph = [0u8; 16];
    let mut idx = 0usize;
    while idx < max && file.read_exact(&mut ph).is_ok() {
        let sec = i32::from_le_bytes([ph[0], ph[1], ph[2], ph[3]]);
        let caplen = read_u32_le(&ph, 8) as usize;
        let origlen = read_u32_le(&ph, 12);
        if caplen == 0 || caplen > 65535 {
            break;
        }
        let mut pkt = vec![0u8; caplen];
        if file.read_exact(&mut pkt).is_err() {
            break;
        }
        let mut obj = Map::new();
        obj.insert("index".into(), Value::from(idx));
        obj.insert("timestamp_sec".into(), Value::from(sec));
        obj.insert("captured_len".into(), Value::from(caplen));
        obj.insert("original_len".into(), Value::from(origlen));
        dissect_packet_brief(&pkt, &mut obj);
        out.push(Value::Object(obj));
        idx += 1;
    }

    Value::Array(out)
}

pub fn inspect_packet_fields(path_str: &str, packet_index: i64) -> Value {
    let trimmed = path_str.trim();
    if trimmed.is_empty() || packet_index < 0 {
        return json!({});
    }
    let path = Path::new(trimmed);
    if !path.exists() {
        return json!({});
    }
    let Ok(mut file) = File::open(path) else {
        return json!({});
    };
    let mut gh = [0u8; 24];
    if file.read_exact(&mut gh).is_err() {
        return json!({});
    }

    let mut ph = [0u8; 16];
    let mut current = 0i64;
    while file.read_exact(&mut ph).is_ok() {
        let caplen = read_u32_le(&ph, 8) as usize;
        if caplen == 0 || caplen > 65535 {
            break;
        }
        let mut pkt = vec![0u8; caplen];
        if file.read_exact(&mut pkt).is_err() {
            break;
        }
        if current == packet_index {
            let mut res = Map::new();
            res.insert("packet_index".into(), Value::from(packet_index));
            res.insert("length_bytes".into(), Value::from(caplen));
            dissect_packet_full(&pkt, &mut res);
            return Value::Object(res);
        }
        current += 1;
    }

    json!({})
}

fn dissect_packet_brief(data: &[u8], out: &mut Map<String, Value>) {
    if data.len() < 14 {
        return;
    }
    let ether_type = (u16::from(data[12]) << 8) | u16::from(data[13]);
    let ip_offset = 14usize;
    if ether_type == 0x0800 && data.len() >= ip_offset + 20 {
        let proto = data[ip_offset + 9];
        let protocol = match proto {
            6 => "TCP".to_string(),
            17 => "UDP".to_string(),
            other => format!("IP_{other}"),
        };
        let src_ip = format_ip(&data[ip_offset + 12..ip_offset + 16]);
        let dst_ip = format_ip(&data[ip_offset + 16..ip_offset + 20]);
        out.insert("protocol".into(), Value::String(protocol));
        out.insert("src_ip".into(), Value::String(src_ip));
        out.insert("dst_ip".into(), Value::String(dst_ip));

        let ihl = usize::from(data[ip_offset] & 0x0F) * 4;
        let trans_offset = ip_offset + ihl;
        if data.len() >= trans_offset + 4 {
            let src_port = (u16::from(data[trans_offset]) << 8) | u16::from(data[trans_offset + 1]);
            let dst_port =
                (u16::from(data[trans_offset + 2]) << 8) | u16::from(data[trans_offset + 3]);
            out.insert("src_port".into(), Value::from(src_port));
            out.insert("dst_port".into(), Value::from(dst_port));
        }
    }
}

fn dissect_packet_full(data: &[u8], out: &mut Map<String, Value>) {
    dissect_packet_brief(data, out);
    if data.len() >= 14 {
        let ether_type = (u16::from(data[12]) << 8) | u16::from(data[13]);
        out.insert(
            "ethernet_header".into(),
            json!({
                "dst_mac": format_mac(&data[0..6]),
                "src_mac": format_mac(&data[6..12]),
                "ethertype": format!("0x{ether_type:04x}"),
            }),
        );
    }
    if data.len() > 54 {
        let payload_len = data.len() - 54;
        out.insert("payload_bytes".into(), Value::from(payload_len));
        let preview_len = payload_len.min(128);
        let preview: String = data[54..54 + preview_len]
            .iter()
            .map(|&b| {
                if (0x20..=0x7E).contains(&b) {
                    b as char
                } else {
                    '.'
                }
            })
            .collect();
        out.insert("payload_preview".into(), Value::String(preview));
    }
}

fn format_ip(d: &[u8]) -> String {
    format!("{}.{}.{}.{}", d[0], d[1], d[2], d[3])
}

fn format_mac(d: &[u8]) -> String {
    format!(
        "{:02x}:{:02x}:{:02x}:{:02x}:{:02x}:{:02x}",
        d[0], d[1], d[2], d[3], d[4], d[5]
    )
}

fn count_pcap_packets(path: &Path, is_pcapng: bool) -> i64 {
    if is_pcapng {
        return 1;
    }
    let Ok(mut file) = File::open(path) else {
        return 0;
    };
    if file.seek(SeekFrom::Start(24)).is_err() {
        return 0;
    }
    let mut count = 0i64;
    let mut ph = [0u8; 16];
    while file.read_exact(&mut ph).is_ok() {
        let caplen = read_u32_le(&ph, 8);
        if caplen == 0 || caplen > 65535 {
            break;
        }
        if file.seek(SeekFrom::Current(i64::from(caplen))).is_err() {
            break;
        }
        count += 1;
    }
    count
}

fn read_u32_le(data: &[u8], offset: usize) -> u32 {
    if offset + 4 > data.len() {
        return 0;
    }
    u32::from_le_bytes([
        data[offset],
        data[offset + 1],
        data[offset + 2],
        data[offset + 3],
    ])
}

fn read_u16_le(data: &[u8], offset: usize) -> u16 {
    if offset + 2 > data.len() {
        return 0;
    }
    u16::from_le_bytes([data[offset], data[offset + 1]])
}

fn shell_quote(s: &str) -> String {
    format!("'{}'", s.replace('\'', "'\\''"))
}

pub fn network_build_capture_plan(
    iface: Option<&str>,
    filter: Option<&str>,
    max_packets: i64,
    out_path: Option<&str>,
) -> Value {
    let final_iface = match iface {
        Some(s) if !s.is_empty() => s,
        _ => "any",
    };
    let count = if max_packets <= 0 {
        100
    } else {
        max_packets.min(1000)
    };
    let path = match out_path {
        Some(p) if !p.is_empty() => p,
        _ => "/data/local/tmp/capture.pcap",
    };
    let mut cmd = format!(
        "tcpdump -i {} -c {} -w {}",
        shell_quote(final_iface),
        count,
        shell_quote(path)
    );
    if let Some(f) = filter
        && !f.trim().is_empty()
    {
        cmd.push(' ');
        cmd.push_str(&shell_quote(f.trim()));
    }
    cmd.push_str(" >/dev/null 2>&1 & echo $!");
    json!({
        "interface": final_iface,
        "max_packets": count,
        "out_file": path,
        "cmd": cmd
    })
}
