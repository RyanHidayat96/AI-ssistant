package com.aissistant.app.inspect.model;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Information regarding a procedure, function, or method discovered during reverse engineering.
 */
public final class ProcedureInfo {

    private final String name;
    private final String demangledName;
    private final long address;
    private final long size;
    private final String section;
    private final List<String> instructions;
    private final String pseudoCode;
    private final List<String> callers;
    private final List<String> callees;
    private final Map<Long, String> comments;

    public ProcedureInfo(String name, String demangledName, long address, long size,
                         String section, List<String> instructions, String pseudoCode,
                         List<String> callers, List<String> callees, Map<Long, String> comments) {
        this.name = name == null ? "" : name;
        this.demangledName = demangledName == null ? this.name : demangledName;
        this.address = address;
        this.size = Math.max(0, size);
        this.section = section == null ? ".text" : section;
        this.instructions = instructions == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(instructions));
        this.pseudoCode = pseudoCode == null ? "" : pseudoCode;
        this.callers = callers == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(callers));
        this.callees = callees == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<>(callees));
        this.comments = comments == null
                ? Collections.<Long, String>emptyMap()
                : Collections.unmodifiableMap(new HashMap<>(comments));
    }

    public String name() { return name; }
    public String demangledName() { return demangledName; }
    public long address() { return address; }
    public long size() { return size; }
    public String section() { return section; }
    public List<String> instructions() { return instructions; }
    public String pseudoCode() { return pseudoCode; }
    public List<String> callers() { return callers; }
    public List<String> callees() { return callees; }
    public Map<Long, String> comments() { return comments; }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("demangled_name", demangledName);
            o.put("address", address);
            o.put("size", size);
            o.put("section", section);
            o.put("pseudo_code", pseudoCode);

            JSONArray ins = new JSONArray();
            for (String i : instructions) ins.put(i);
            o.put("instructions", ins);

            JSONArray crs = new JSONArray();
            for (String c : callers) crs.put(c);
            o.put("callers", crs);

            JSONArray ces = new JSONArray();
            for (String c : callees) ces.put(c);
            o.put("callees", ces);

            JSONObject cmts = new JSONObject();
            for (Map.Entry<Long, String> e : comments.entrySet()) {
                cmts.put(String.valueOf(e.getKey()), e.getValue());
            }
            o.put("comments", cmts);
        } catch (JSONException ignored) { }
        return o;
    }

    public static ProcedureInfo fromJson(JSONObject o) {
        if (o == null) return new ProcedureInfo("", "", 0, 0, ".text", null, "", null, null, null);

        ArrayList<String> ins = new ArrayList<>();
        JSONArray insArr = o.optJSONArray("instructions");
        if (insArr != null) {
            for (int i = 0; i < insArr.length(); i++) ins.add(insArr.optString(i, ""));
        }

        ArrayList<String> callers = new ArrayList<>();
        JSONArray crsArr = o.optJSONArray("callers");
        if (crsArr != null) {
            for (int i = 0; i < crsArr.length(); i++) callers.add(crsArr.optString(i, ""));
        }

        ArrayList<String> callees = new ArrayList<>();
        JSONArray cesArr = o.optJSONArray("callees");
        if (cesArr != null) {
            for (int i = 0; i < cesArr.length(); i++) callees.add(cesArr.optString(i, ""));
        }

        HashMap<Long, String> comments = new HashMap<>();
        JSONObject cmtsObj = o.optJSONObject("comments");
        if (cmtsObj != null) {
            Iterator<String> keys = cmtsObj.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try {
                    long addr = Long.parseLong(k);
                    comments.put(addr, cmtsObj.optString(k, ""));
                } catch (NumberFormatException ignored) { }
            }
        }

        return new ProcedureInfo(
                o.optString("name", ""),
                o.optString("demangled_name", ""),
                o.optLong("address", 0),
                o.optLong("size", 0),
                o.optString("section", ".text"),
                ins,
                o.optString("pseudo_code", ""),
                callers,
                callees,
                comments
        );
    }
}
