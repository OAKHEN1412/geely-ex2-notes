package com.oakhen.nav;

/** Thai (and minimal English) turn-by-turn wording from OSRM maneuvers. Pure Java. */
public final class ThaiText {
    private ThaiText() { }

    /** A spoken/shown cue emitted by the guidance engine. */
    public static final class Cue {
        public final Route.Step step;
        public final double distance;   // metres to the maneuver; <= 0 means "now"
        public final boolean arrived;
        public final boolean start;

        public Cue(Route.Step step, double distance, boolean arrived, boolean start) {
            this.step = step;
            this.distance = distance;
            this.arrived = arrived;
            this.start = start;
        }
    }

    public static String distance(double m) {
        if (m < 1000) {
            long v = m < 100 ? Math.round(m / 10.0) * 10 : Math.round(m / 50.0) * 50;
            if (v < 10) v = 10;
            return v + " เมตร";
        }
        double km = Math.round(m / 100.0) / 10.0;
        String s = km == Math.floor(km) ? String.valueOf((long) km) : String.valueOf(km);
        return s + " กิโลเมตร";
    }

    public static String dirWord(String modifier) {
        switch (modifier) {
            case "left": return "ซ้าย";
            case "right": return "ขวา";
            case "slight left": return "ซ้ายเล็กน้อย";
            case "slight right": return "ขวาเล็กน้อย";
            case "sharp left": return "ซ้ายหักศอก";
            case "sharp right": return "ขวาหักศอก";
            default: return "";
        }
    }

    private static String onto(String name) {
        return name.isEmpty() ? "" : " เข้าสู่ " + name;
    }

    /** The maneuver sentence without a distance, e.g. "เลี้ยวขวา เข้าสู่ ถนนพหลโยธิน". */
    public static String instruction(String type, String modifier, int exit, String name) {
        String dir = dirWord(modifier);
        switch (type) {
            case "depart":
                return "เริ่มออกเดินทาง" + (name.isEmpty() ? "" : " บน " + name);
            case "arrive":
                if (modifier.equals("left")) return "ถึงจุดหมายแล้ว อยู่ทางซ้าย";
                if (modifier.equals("right")) return "ถึงจุดหมายแล้ว อยู่ทางขวา";
                return "ถึงจุดหมายแล้ว";
            case "roundabout":
            case "rotary":
                return (exit > 0 ? "เข้าวงเวียน แล้วออกทางออกที่ " + exit : "เข้าวงเวียน") + onto(name);
            case "exit roundabout":
            case "exit rotary":
                return "ออกจากวงเวียน" + onto(name);
            case "on ramp":
                return (dir.isEmpty() ? "ขึ้นทางขึ้น" : "ขึ้นทางขึ้นไปทาง" + dir) + onto(name);
            case "off ramp":
                return (dir.isEmpty() ? "ออกทางออก" : "ออกทางออกด้าน" + dir) + onto(name);
            case "fork":
                return (dir.isEmpty() ? "ตรงทางแยก ไปตรง" : "ตรงทางแยก ชิด" + dir) + onto(name);
            case "merge":
                return (dir.isEmpty() ? "ตรงไปรวมกับเส้นทางหลัก" : "ชิด" + dir + "เพื่อรวมกับเส้นทางหลัก") + onto(name);
            case "end of road":
                return "สุดถนน " + turn(modifier) + onto(name);
            default: // turn, new name, continue, roundabout turn, notification, ...
                return turn(modifier) + onto(name);
        }
    }

    public static String instruction(Route.Step s) {
        return instruction(s.type, s.modifier, s.exit, s.name);
    }

    private static String turn(String modifier) {
        if (modifier.equals("uturn")) return "กลับรถ";
        if (modifier.equals("straight") || modifier.isEmpty()) return "ตรงไป";
        return "เลี้ยว" + dirWord(modifier);
    }

    /** Text for the guidance banner / voice: "อีก 300 เมตร เลี้ยวขวา ..." */
    public static String speak(Cue c) {
        if (c.arrived) return "ถึงจุดหมายแล้ว";
        if (c.start) return instruction(c.step);
        if (c.distance <= 20) return instruction(c.step);
        if (c.step.type.equals("arrive")) return "อีก " + distance(c.distance) + " ถึงจุดหมาย";
        return "อีก " + distance(c.distance) + " " + instruction(c.step);
    }

    /** Big glyph for the banner. */
    public static String arrow(String type, String modifier) {
        if (type.equals("arrive")) return "⚑";
        if (type.equals("roundabout") || type.equals("rotary")) return "⟳";
        switch (modifier) {
            case "left": return "←";
            case "right": return "→";
            case "slight left": return "↖";
            case "slight right": return "↗";
            case "sharp left": return "↙";
            case "sharp right": return "↘";
            case "uturn": return "↶";
            default: return "↑";
        }
    }

    // ---- minimal English fallback, used only when no Thai TTS voice is installed ----
    public static String speakEnglish(Cue c) {
        if (c.arrived) return "You have arrived";
        String ins = englishInstruction(c.step);
        if (c.start || c.distance <= 20) return ins;
        long d = c.distance < 1000 ? Math.round(c.distance / 10.0) * 10 : Math.round(c.distance / 100.0) * 100;
        String dist = c.distance < 1000 ? d + " meters" : (d / 1000.0) + " kilometers";
        return "In " + dist + ", " + ins;
    }

    static String englishInstruction(Route.Step s) {
        String m = s.modifier;
        String dir = m.replace("uturn", "u-turn");
        String onto = s.name.isEmpty() ? "" : " onto " + s.name;
        switch (s.type) {
            case "depart": return "Start driving";
            case "arrive": return "You have arrived";
            case "roundabout": case "rotary":
                return "Enter the roundabout" + (s.exit > 0 ? " and take exit " + s.exit : "") + onto;
            case "exit roundabout": case "exit rotary": return "Exit the roundabout" + onto;
            case "on ramp": return "Take the ramp" + onto;
            case "off ramp": return "Take the exit" + onto;
            case "fork": return "Keep " + (dir.isEmpty() ? "straight" : dir.replace("slight ", "")) + " at the fork" + onto;
            case "merge": return "Merge" + onto;
            default:
                if (m.equals("uturn")) return "Make a U-turn";
                if (m.equals("straight") || m.isEmpty()) return "Continue straight" + onto;
                return "Turn " + dir + onto;
        }
    }
}
