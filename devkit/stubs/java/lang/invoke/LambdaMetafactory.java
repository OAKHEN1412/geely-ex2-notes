package java.lang.invoke;

/** stub สำหรับ "คอมไพล์" lambda กับ android28.jar (ไม่มีคลาสนี้) — D8 desugar lambda ทิ้งหมด คลาสนี้ไม่เข้า dex */
public final class LambdaMetafactory {
    private LambdaMetafactory() {}
    public static CallSite metafactory(MethodHandles.Lookup c, String n, MethodType t, MethodType s, MethodHandle i, MethodType it) { return null; }
    public static CallSite altMetafactory(MethodHandles.Lookup c, String n, MethodType t, Object... a) { return null; }
}
