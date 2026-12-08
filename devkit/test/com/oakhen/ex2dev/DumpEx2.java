package com.oakhen.ex2dev;

import java.io.FileOutputStream;

/** เขียนข้อความที่ OAKHEN ติดตั้งลง Termux ออกเป็นไฟล์ (ex2 / CLAUDE.md / voice prompt) ให้สคริปต์ทดสอบ bash ใช้ */
public class DumpEx2 {
    public static void main(String[] a) throws Exception {
        write(a[0] + "/ex2", ClaudeCodeText.EX2);
        write(a[0] + "/CLAUDE.md", ClaudeCodeText.CLAUDE_MD);
        write(a[0] + "/voice_prompt.txt", ClaudeCodeText.VOICE_PROMPT);
    }
    static void write(String f, String s) throws Exception {
        FileOutputStream o = new FileOutputStream(f);
        o.write(s.getBytes("UTF-8"));
        o.close();
    }
}
