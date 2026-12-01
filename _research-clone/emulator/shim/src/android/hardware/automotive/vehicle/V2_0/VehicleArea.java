package android.hardware.automotive.vehicle.V2_0;

/** Emulator-only stand-in, see VehicleProperty. */
public final class VehicleArea {
    private VehicleArea() { }
    public static final String toString(int o) { return "0x" + Integer.toHexString(o); }
    public static final String dumpBitfield(int o) { return "0x" + Integer.toHexString(o); }
}
