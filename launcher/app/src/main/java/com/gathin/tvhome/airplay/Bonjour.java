package com.gathin.tvhome.airplay;


import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the receiver announces about itself, as an Apple TV does: the TXT records of _airplay._tcp (screen mirroring,
 * video) and _raop._tcp (sound). Mdns sends them; /info repeats the AirPlay one.
 */
final class Bonjour {
    static final String FEATURES = "0x5A7FFEE6";   // bit 27: legacy pairing, which this receiver speaks

    private Bonjour() {
    }

    static Map<String, String> airplayTxt(Identity id) {
        Map<String, String> t = new LinkedHashMap<>();
        t.put("deviceid", id.deviceId());
        t.put("features", FEATURES);
        t.put("flags", "0x4");
        t.put("model", "AppleTV3,2");
        t.put("pk", id.publicKeyHex());
        t.put("pi", "2e388006-13ba-4041-9a67-25dd4a43d536");
        t.put("srcvers", "220.68");
        t.put("vv", "2");
        return t;
    }

    static Map<String, String> raopTxt(Identity id) {
        Map<String, String> t = new LinkedHashMap<>();
        t.put("ch", "2");
        t.put("cn", "0,1,2,3");
        t.put("da", "true");
        t.put("et", "0,3,5");
        t.put("vv", "2");
        t.put("ft", FEATURES);
        t.put("am", "AppleTV3,2");
        t.put("md", "0,1,2");
        t.put("rhd", "5.6.0.0");
        t.put("pw", "false");
        t.put("sr", "44100");
        t.put("ss", "16");
        t.put("sv", "false");
        t.put("tp", "UDP");
        t.put("txtvers", "1");
        t.put("sf", "0x4");
        t.put("vs", "220.68");
        t.put("vn", "65537");
        t.put("pk", id.publicKeyHex());
        return t;
    }

    /** A TXT record as it goes on the wire (length-prefixed key=value strings), for /info's txtAirPlay. */
    static byte[] txtBytes(Map<String, String> txt) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Map.Entry<String, String> e : txt.entrySet()) {
            byte[] s = (e.getKey() + "=" + e.getValue()).getBytes(StandardCharsets.UTF_8);
            out.write(s.length);
            out.write(s, 0, s.length);
        }
        return out.toByteArray();
    }
}
