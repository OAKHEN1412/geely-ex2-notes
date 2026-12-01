import SwiftUI
import UIKit

@main
struct OAKHENApp: App {
    @StateObject private var model = AppModel()

    init() {
        AlertCenter.shared.setup()   // ต้องลงทะเบียน background task ก่อน launch เสร็จ
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(model)
        }
    }
}

/// สีพื้นให้ตรงกับ dash.html (--bg) เพื่อไม่ให้กระพริบขาวตอนโหลดในโหมดมืด
enum Theme {
    static let background = UIColor { traits in
        traits.userInterfaceStyle == .dark
            ? UIColor(red: 0x1a / 255.0, green: 0x19 / 255.0, blue: 0x17 / 255.0, alpha: 1)
            : UIColor(red: 0xf6 / 255.0, green: 0xf3 / 255.0, blue: 0xee / 255.0, alpha: 1)
    }
}
