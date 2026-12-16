//! Artifact, ELF binary, network PCAP, managed runtime, and ledger engines.

use serde_json::Value;

pub mod artifact;
pub mod binary;
pub mod ledger;
pub mod managed;
pub mod network;

pub(crate) fn dispatch(name: &str, args: &[Value]) -> Result<Value, String> {
    match name {
        // --- artifact.rs ---
        "inspectArtifact" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(artifact::inspect_artifact(&p).to_string()))
        }
        "inspectAsar" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(artifact::inspect_asar(&p).to_string()))
        }
        "extractArtifact" => {
            let arc: String = crate::codec::arg(args, 0)?;
            let out: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                artifact::extract_artifact(&arc, &out).to_string(),
            ))
        }
        "inspectPlist" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(artifact::inspect_plist(&p).to_string()))
        }
        "inspectFirmwareRegions" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                artifact::inspect_firmware_regions(&p).to_string(),
            ))
        }
        "compareArtifacts" => {
            let a: String = crate::codec::arg(args, 0)?;
            let b: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                artifact::compare_artifacts(&a, &b).to_string(),
            ))
        }
        "compareBundles" => {
            let a: String = crate::codec::arg(args, 0)?;
            let b: String = crate::codec::arg(args, 1)?;
            Ok(Value::String(artifact::compare_bundles(&a, &b).to_string()))
        }

        // --- network.rs ---
        "inspectPcapCapture" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(network::inspect_pcap_capture(&p).to_string()))
        }
        "inspectPacketCapture" => {
            let p: String = crate::codec::arg(args, 0)?;
            let limit: i64 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                network::inspect_packet_capture(&p, limit).to_string(),
            ))
        }
        "inspectPacketFields" => {
            let p: String = crate::codec::arg(args, 0)?;
            let idx: i64 = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                network::inspect_packet_fields(&p, idx).to_string(),
            ))
        }

        // --- binary.rs ---
        "binaryInspectHeader" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(binary::binary_inspect_header(&p).to_string()))
        }
        "binaryListElfSections" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                binary::binary_list_elf_sections(&p).to_string(),
            ))
        }
        "binaryParseReadelfSections" => {
            let s: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                binary::binary_parse_readelf_sections(s.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "binaryParseReadelfSymbols" => {
            let s: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                binary::binary_parse_readelf_symbols(s.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "binaryListStrings" => {
            let p: String = crate::codec::arg(args, 0)?;
            let min_len: i64 = crate::codec::arg(args, 1)?;
            let limit: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                binary::binary_list_strings(&p, min_len, limit).to_string(),
            ))
        }
        "binarySearchStrings" => {
            let p: String = crate::codec::arg(args, 0)?;
            let q: Option<String> = crate::codec::arg(args, 1)?;
            let limit: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                binary::binary_search_strings(&p, q.as_deref().unwrap_or(""), limit).to_string(),
            ))
        }
        "binaryReadBytesHexDump" => {
            let p: String = crate::codec::arg(args, 0)?;
            let off: i64 = crate::codec::arg(args, 1)?;
            let len: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(binary::binary_read_bytes_hex_dump(
                &p, off, len,
            )))
        }

        // --- managed.rs ---
        "managedIdentifyFlutter" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                managed::managed_identify_flutter(&p).to_string(),
            ))
        }
        "managedInspectWasm" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(managed::managed_inspect_wasm(&p).to_string()))
        }
        "managedInspectSqliteHeader" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                managed::managed_inspect_sqlite_header(&p).to_string(),
            ))
        }
        "managedInspectEvm" => {
            let hex: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                managed::managed_inspect_evm(hex.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "managedIsElf" => {
            let p: String = crate::codec::arg(args, 0)?;
            Ok(Value::Bool(managed::managed_is_elf(&p)))
        }

        // --- ledger.rs ---
        "ledgerNew" => {
            let target: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(ledger::ledger_new(
                target.as_deref().unwrap_or(""),
            )))
        }
        "ledgerFromJson" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(ledger::ledger_from_json(
                raw.as_deref().unwrap_or("{}"),
            )))
        }
        "ledgerTarget" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(ledger::ledger_target(h)))
        }
        "ledgerAddObligation" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            let desc: Option<String> = crate::codec::arg(args, 2)?;
            ledger::ledger_add_obligation(
                h,
                id.as_deref().unwrap_or(""),
                desc.as_deref().unwrap_or(""),
            );
            Ok(Value::Null)
        }
        "ledgerResolveObligation" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::Bool(ledger::ledger_resolve_obligation(
                h,
                id.as_deref().unwrap_or(""),
            )))
        }
        "ledgerRecordUnknown" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            let desc: Option<String> = crate::codec::arg(args, 2)?;
            let hyp: Option<String> = crate::codec::arg(args, 3)?;
            ledger::ledger_record_unknown(
                h,
                id.as_deref().unwrap_or(""),
                desc.as_deref().unwrap_or(""),
                hyp.as_deref().unwrap_or(""),
                crate::codec::now_millis(),
            );
            Ok(Value::Null)
        }
        "ledgerResolveUnknown" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            let ev: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::Bool(ledger::ledger_resolve_unknown(
                h,
                id.as_deref().unwrap_or(""),
                ev.as_deref().unwrap_or(""),
                crate::codec::now_millis(),
            )))
        }
        "ledgerAddCallPath" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let path_json: Option<String> = crate::codec::arg(args, 1)?;
            ledger::ledger_add_call_path(h, path_json.as_deref().unwrap_or("[]"));
            Ok(Value::Null)
        }
        "ledgerCoverage" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::from(ledger::ledger_coverage(h)))
        }
        "ledgerToJson" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(ledger::ledger_to_json(h)))
        }
        "ledgerBuildDefaults" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let opts: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(ledger::ledger_build_defaults(
                h,
                opts.as_deref(),
                crate::codec::now_millis(),
            )))
        }
        "ledgerEvaluateCoverage" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                ledger::ledger_evaluate_coverage(h).to_string(),
            ))
        }
        "ledgerVerifyUnknown" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let id: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                ledger::ledger_verify_unknown(h, id.as_deref().unwrap_or("")).to_string(),
            ))
        }
        "ledgerBuildCallPath" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let from: Option<String> = crate::codec::arg(args, 1)?;
            let to: Option<String> = crate::codec::arg(args, 2)?;
            let inter: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                ledger::ledger_build_call_path(h, from.as_deref(), to.as_deref(), inter.as_deref())
                    .to_string(),
            ))
        }
        "ledgerGetCallGraph" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(ledger::ledger_get_call_graph(h).to_string()))
        }
        "bundleNew" => {
            let id: Option<String> = crate::codec::arg(args, 0)?;
            let tgt: Option<String> = crate::codec::arg(args, 1)?;
            let created: i64 = crate::codec::arg(args, 2)?;
            let prov: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::from(ledger::bundle_new(
                id.as_deref().unwrap_or(""),
                tgt.as_deref().unwrap_or(""),
                created,
                prov.as_deref().unwrap_or(""),
                crate::codec::now_millis(),
            )))
        }
        "bundleFromJson" => {
            let raw: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::from(ledger::bundle_from_json(
                raw.as_deref().unwrap_or("{}"),
                crate::codec::now_millis(),
            )))
        }
        "bundleMeta" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(ledger::bundle_meta(h).to_string()))
        }
        "bundleAddObservation" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let src: Option<String> = crate::codec::arg(args, 1)?;
            let obs: Option<String> = crate::codec::arg(args, 2)?;
            let lim: Option<String> = crate::codec::arg(args, 3)?;
            ledger::bundle_add_observation(
                h,
                src.as_deref().unwrap_or(""),
                obs.as_deref().unwrap_or(""),
                lim.as_deref().unwrap_or(""),
                crate::codec::now_millis(),
            );
            Ok(Value::Null)
        }
        "bundleAddArtifact" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let p: Option<String> = crate::codec::arg(args, 1)?;
            let hash: Option<String> = crate::codec::arg(args, 2)?;
            let kind: Option<String> = crate::codec::arg(args, 3)?;
            ledger::bundle_add_artifact(
                h,
                p.as_deref().unwrap_or(""),
                hash.as_deref().unwrap_or(""),
                kind.as_deref().unwrap_or("binary"),
                crate::codec::now_millis(),
            );
            Ok(Value::Null)
        }
        "bundleToJson" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(ledger::bundle_to_json(h)))
        }
        "bundleExportFile" => {
            let bh: i64 = crate::codec::arg(args, 0)?;
            let lh: i64 = crate::codec::arg(args, 1)?;
            let exp: Option<String> = crate::codec::arg(args, 2)?;
            let base: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                ledger::bundle_export_file(
                    bh,
                    lh,
                    exp.as_deref(),
                    base.as_deref(),
                    crate::codec::now_millis(),
                )
                .to_string(),
            ))
        }
        "bundleImportFile" => {
            let imp: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                ledger::bundle_import_file(
                    imp.as_deref().unwrap_or(""),
                    crate::codec::now_millis(),
                )
                .to_string(),
            ))
        }
        "binaryStateNew" => Ok(Value::Number(binary::binary_state_new().into())),
        "binarySetComment" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let addr: i64 = crate::codec::arg(args, 1)?;
            let comment: Option<String> = crate::codec::arg(args, 2)?;
            binary::binary_set_comment(h, addr, comment.as_deref().unwrap_or(""));
            Ok(Value::Null)
        }
        "binaryGetComment" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let addr: i64 = crate::codec::arg(args, 1)?;
            Ok(binary::binary_get_comment(h, addr)
                .map(Value::String)
                .unwrap_or(Value::Null))
        }
        "binarySetBookmark" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let addr: i64 = crate::codec::arg(args, 1)?;
            let label: Option<String> = crate::codec::arg(args, 2)?;
            binary::binary_set_bookmark(h, addr, label.as_deref().unwrap_or(""));
            Ok(Value::Null)
        }
        "binaryUnsetBookmark" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            let addr: i64 = crate::codec::arg(args, 1)?;
            binary::binary_unset_bookmark(h, addr);
            Ok(Value::Null)
        }
        "binaryListBookmarks" => {
            let h: i64 = crate::codec::arg(args, 0)?;
            Ok(Value::String(binary::binary_list_bookmarks(h).to_string()))
        }
        "binaryParseElfNeeded" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                serde_json::to_string(&binary::binary_parse_elf_needed(
                    out.as_deref().unwrap_or(""),
                ))
                .map_err(|e| e.to_string())?,
            ))
        }
        "binaryFilterProcedures" => {
            let raw_syms: Option<String> = crate::codec::arg(args, 0)?;
            let syms: Vec<Value> = raw_syms
                .as_deref()
                .and_then(|s| serde_json::from_str::<Vec<Value>>(s).ok())
                .unwrap_or_default();
            Ok(Value::String(
                binary::binary_filter_procedures(&syms).to_string(),
            ))
        }
        "binaryProcedureAssemblyCmd" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            let name: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(binary::binary_procedure_assembly_cmd(
                p.as_deref().unwrap_or(""),
                name.as_deref(),
            )))
        }
        "binaryParseProcedureAssembly" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            let name: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                binary::binary_parse_procedure_assembly(
                    out.as_deref().unwrap_or(""),
                    name.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "managedDartAotCmd" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(managed::managed_dart_aot_cmd(
                p.as_deref().unwrap_or(""),
            )))
        }
        "managedParseDartAot" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            let is_elf: bool = crate::codec::arg(args, 1)?;
            let file_size: i64 = crate::codec::arg(args, 2)?;
            let out: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                managed::managed_parse_dart_aot(
                    p.as_deref().unwrap_or(""),
                    is_elf,
                    file_size,
                    out.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "managedGoVerCmd" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(managed::managed_go_ver_cmd(
                p.as_deref().unwrap_or(""),
            )))
        }
        "managedGoMainCmd" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(managed::managed_go_main_cmd(
                p.as_deref().unwrap_or(""),
            )))
        }
        "managedParseGoBinary" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            let ver: Option<String> = crate::codec::arg(args, 1)?;
            let main_out: Option<String> = crate::codec::arg(args, 2)?;
            Ok(Value::String(
                managed::managed_parse_go_binary(
                    p.as_deref().unwrap_or(""),
                    ver.as_deref().unwrap_or(""),
                    main_out.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "managedRustCmd" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(managed::managed_rust_cmd(
                p.as_deref().unwrap_or(""),
            )))
        }
        "managedParseRustBinary" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            let out: Option<String> = crate::codec::arg(args, 1)?;
            Ok(Value::String(
                managed::managed_parse_rust_binary(
                    p.as_deref().unwrap_or(""),
                    out.as_deref().unwrap_or(""),
                )
                .to_string(),
            ))
        }
        "managedParseSqliteTables" => {
            let out: Option<String> = crate::codec::arg(args, 0)?;
            Ok(Value::String(
                serde_json::to_string(&managed::managed_parse_sqlite_tables(
                    out.as_deref().unwrap_or(""),
                ))
                .map_err(|e| e.to_string())?,
            ))
        }
        "managedBuildSqliteQueryCmd" => {
            let p: Option<String> = crate::codec::arg(args, 0)?;
            let q: Option<String> = crate::codec::arg(args, 1)?;
            let limit: i64 = crate::codec::arg(args, 2)?;
            Ok(Value::String(managed::managed_build_sqlite_query_cmd(
                p.as_deref().unwrap_or(""),
                q.as_deref().unwrap_or(""),
                limit,
            )))
        }
        "networkBuildCapturePlan" => {
            let iface: Option<String> = crate::codec::arg(args, 0)?;
            let filter: Option<String> = crate::codec::arg(args, 1)?;
            let max_packets: i64 = crate::codec::arg(args, 2)?;
            let out_path: Option<String> = crate::codec::arg(args, 3)?;
            Ok(Value::String(
                network::network_build_capture_plan(
                    iface.as_deref(),
                    filter.as_deref(),
                    max_packets,
                    out_path.as_deref(),
                )
                .to_string(),
            ))
        }
        _ => Err(format!("no function `{name}`")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs::File;
    use std::io::Write;
    use std::time::{SystemTime, UNIX_EPOCH};
    use zip::write::SimpleFileOptions;

    fn temp_dir(tag: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let d = std::env::temp_dir().join(format!("inspect_extra_{tag}_{nanos}"));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn artifact_asar_zip_slip_and_firmware() {
        let dir = temp_dir("art");
        let elf = dir.join("test.elf");
        std::fs::write(&elf, [0x7F, b'E', b'L', b'F', 2, 1, 1, 0]).unwrap();
        let info = artifact::inspect_artifact(elf.to_str().unwrap());
        assert_eq!(info["detected_type"], "ELF");
        assert_eq!(info["size_bytes"], 8);

        let manifest = r#"{"files":{"main.js":{"size":42,"offset":"0"},"package.json":{"size":20,"offset":"42"}}}"#;
        let json_len = manifest.len() as u32;
        let mut asar_bytes = Vec::new();
        asar_bytes.extend_from_slice(&4u32.to_le_bytes());
        asar_bytes.extend_from_slice(&(json_len + 8).to_le_bytes());
        asar_bytes.extend_from_slice(&(json_len + 4).to_le_bytes());
        asar_bytes.extend_from_slice(&json_len.to_le_bytes());
        asar_bytes.extend_from_slice(manifest.as_bytes());
        let asar = dir.join("app.asar");
        std::fs::write(&asar, asar_bytes).unwrap();
        let asar_res = artifact::inspect_asar(asar.to_str().unwrap());
        assert_eq!(asar_res["valid_asar"], true);
        assert_eq!(asar_res["total_files_count"], 2);

        // Zip Slip rejection test
        let unsafe_zip = dir.join("unsafe.zip");
        let out_dir = dir.join("out");
        {
            let f = File::create(&unsafe_zip).unwrap();
            let mut zw = zip::ZipWriter::new(f);
            zw.start_file("../escaped.txt", SimpleFileOptions::default())
                .unwrap();
            zw.write_all(b"evil").unwrap();
            zw.finish().unwrap();
        }
        let ex =
            artifact::extract_artifact(unsafe_zip.to_str().unwrap(), out_dir.to_str().unwrap());
        assert!(ex.get("success").is_none());
        assert!(
            ex["error"]
                .as_str()
                .unwrap()
                .contains("escapes destination")
        );
        assert!(!dir.join("escaped.txt").exists());

        // Firmware scan
        let fw = dir.join("fw.bin");
        let mut fw_bytes = vec![0u8; 32];
        fw_bytes.extend_from_slice(b"hsqs\0\0\0\0");
        fw_bytes.extend_from_slice(&[0x1F, 0x8B, 8, 0]);
        std::fs::write(&fw, fw_bytes).unwrap();
        let fw_res = artifact::inspect_firmware_regions(fw.to_str().unwrap());
        let sigs = fw_res["discovered_signatures"].as_array().unwrap();
        assert!(sigs.len() >= 2);

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn pcap_elf_managed_and_ledger_roundtrip() {
        let dir = temp_dir("all");
        let pcap = dir.join("cap.pcap");
        let mut pkt = Vec::new();
        pkt.extend_from_slice(&[0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 0x08, 0x00]);
        pkt.extend_from_slice(&[0x45, 0x00, 0x00, 44, 0, 1, 0, 0, 64, 6, 0, 0]);
        pkt.extend_from_slice(&[192, 168, 1, 100, 8, 8, 8, 8]);
        pkt.extend_from_slice(&[
            0xd4, 0x31, 0x01, 0xbb, 0, 0, 0, 1, 0, 0, 0, 0, 0x50, 0x02, 0xff, 0xff, 0, 0, 0, 0,
        ]);
        pkt.extend_from_slice(b"HTTP");
        let mut pcap_bytes = Vec::new();
        pcap_bytes.extend_from_slice(&0xa1b2c3d4u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&2u16.to_le_bytes());
        pcap_bytes.extend_from_slice(&4u16.to_le_bytes());
        pcap_bytes.extend_from_slice(&0u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&0u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&65535u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&1u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&1_700_000_000u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&0u32.to_le_bytes());
        pcap_bytes.extend_from_slice(&(pkt.len() as u32).to_le_bytes());
        pcap_bytes.extend_from_slice(&(pkt.len() as u32).to_le_bytes());
        pcap_bytes.extend_from_slice(&pkt);
        std::fs::write(&pcap, pcap_bytes).unwrap();
        let cap = network::inspect_pcap_capture(pcap.to_str().unwrap());
        assert_eq!(cap["valid_pcap"], true);
        assert_eq!(cap["total_packets"], 1);
        let pkts = network::inspect_packet_capture(pcap.to_str().unwrap(), 10);
        assert_eq!(pkts[0]["protocol"], "TCP");
        assert_eq!(pkts[0]["dst_port"], 443);

        // EVM + Ledger
        let evm = managed::managed_inspect_evm("608063a9059cbb1461003b");
        assert_eq!(evm["selectors_count"], 1);

        let lh = ledger::ledger_new("com.target");
        ledger::ledger_build_defaults(lh, None, 1000);
        assert!(ledger::ledger_resolve_obligation(lh, "obl_manifest"));
        let cov = ledger::ledger_evaluate_coverage(lh);
        assert!(cov["coverage_percentage"].as_f64().unwrap() > 0.0);

        let bh = ledger::bundle_new("b1", "com.target", 1000, "test", 1000);
        ledger::bundle_add_observation(bh, "cmd", "obs", "", 1000);
        let export_file = dir.join("exp.json");
        let exp =
            ledger::bundle_export_file(bh, lh, Some(export_file.to_str().unwrap()), None, 1000);
        assert_eq!(exp["target"], "com.target");
        let imp = ledger::bundle_import_file(export_file.to_str().unwrap(), 2000);
        assert_eq!(imp["imported"], true);
        assert_eq!(imp["observations_count"], 1);

        let _ = std::fs::remove_dir_all(&dir);
    }
}
