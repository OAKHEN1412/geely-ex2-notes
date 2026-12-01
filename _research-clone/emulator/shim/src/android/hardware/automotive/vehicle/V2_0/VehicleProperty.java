package android.hardware.automotive.vehicle.V2_0;

/**
 * Emulator-only stand-in. On the car this HIDL-generated class sits in the boot classpath (not pulled);
 * the ECarX jars only call toString()/dumpBitfield() on it for log text (the constants are inlined at compile time).
 */
public final class VehicleProperty {
    private VehicleProperty() { }
    public static final String toString(int o) { return "0x" + Integer.toHexString(o); }
    public static final String dumpBitfield(int o) { return "0x" + Integer.toHexString(o); }
}
