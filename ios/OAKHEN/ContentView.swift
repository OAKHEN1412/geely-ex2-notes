import SwiftUI
import UIKit

struct ContentView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var showSettings = false

    var body: some View {
        VStack(spacing: 0) {
            Button {
                showSettings = true
            } label: {
                StatusPill(text: model.pillText)
            }
            .buttonStyle(.plain)
            .accessibilityHint(Text("แตะเพื่อตั้งค่าการเชื่อมต่อ"))
            .padding(.horizontal, 16)
            .padding(.top, 4)
            .padding(.bottom, 6)
            .frame(maxWidth: .infinity)

            DashWebView(model: model)
                .ignoresSafeArea(edges: .bottom)
        }
        .background(Color(Theme.background).ignoresSafeArea())
        .sheet(isPresented: $showSettings) {
            SettingsView()
                .environmentObject(model)
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active { model.appBecameActive() }
            if phase == .background { model.appEnteredBackground() }
        }
    }
}

struct StatusPill: View {
    let text: String

    var body: some View {
        Text(text)
            .font(.footnote.weight(.semibold))
            .lineLimit(1)
            .truncationMode(.middle)
            .padding(.horizontal, 14)
            .padding(.vertical, 7)
            .background(.ultraThinMaterial, in: Capsule())
            .overlay(Capsule().stroke(Color.primary.opacity(0.12), lineWidth: 0.5))
    }
}

struct SettingsView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var testResult: String?
    @State private var testing = false

    var body: some View {
        NavigationView {
            Form {
                Section(header: Text("วิธีเชื่อมต่อกับรถ"), footer: Text(model.mode.explanation)) {
                    Picker("โหมด", selection: $model.mode) {
                        ForEach(TransportMode.allCases) { m in
                            Text(m.title).tag(m)
                        }
                    }
                    .pickerStyle(.segmented)
                }

                Section(header: Text("Bluetooth"),
                        footer: Text("แอปจะต่อรถคันที่เคยต่อก่อน ถ้าไม่เจอจะเลือกคันที่สัญญาณแรงที่สุด")) {
                    HStack(alignment: .firstTextBaseline) {
                        Text("สถานะ")
                        Spacer()
                        Text(model.ble.statusText)
                            .foregroundColor(.secondary)
                            .multilineTextAlignment(.trailing)
                    }
                    if let name = model.ble.deviceName {
                        HStack {
                            Text("รถที่จำไว้")
                            Spacer()
                            Text(name).foregroundColor(.secondary)
                        }
                    }
                    Button("ค้นหารถใหม่") {
                        model.ble.rescan()
                    }
                    .disabled(model.mode == .http)
                    Button("ลืมรถคันนี้", role: .destructive) {
                        model.ble.forgetDevice()
                    }
                    .disabled(!model.ble.hasRememberedDevice && model.ble.deviceName == nil)
                }

                Section(header: Text("Wi-Fi / Tailscale (HTTP)"),
                        footer: Text("ใส่ที่อยู่หน้าเว็บของจอรถ เช่น http://172.20.10.5:8088 (hotspot ของ iPhone) หรือ IP Tailscale ของจอรถ · ใช้เมื่อเลือกโหมด Wi-Fi/HTTP หรืออัตโนมัติ")) {
                    TextField("http://172.20.10.5:8088", text: $model.httpURL)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .disableAutocorrection(true)
                    Button(testing ? "กำลังทดสอบ…" : "ทดสอบการเชื่อมต่อ") {
                        runTest()
                    }
                    .disabled(testing || model.httpBaseURL == nil)
                    if let r = testResult {
                        Text(r)
                            .font(.footnote)
                            .foregroundColor(.secondary)
                    }
                }

                Section(header: Text("วิธีใช้")) {
                    HelpRow(number: "1", text: "เปิด Bluetooth สำหรับแอป iPhone ในหน้าการเชื่อมต่อบนจอรถก่อน")
                    HelpRow(number: "2", text: "เปิด Bluetooth ของ iPhone แล้วรอให้ป้ายด้านบนขึ้น 🔵 Bluetooth")
                    HelpRow(number: "3", text: "จับคู่ด้วย PIN 6 หลักที่โชว์บนจอรถ (ทำครั้งเดียว)")
                    HelpRow(number: "4", text: "ถ้า Bluetooth ไม่ติด: ต่อ iPhone กับรถผ่าน Wi-Fi/hotspot แล้วใส่ที่อยู่ HTTP ด้านบน")
                }

                Section {
                    Button("โหลดหน้าใหม่") {
                        model.reloadDash()
                        dismiss()
                    }
                }
            }
            .navigationTitle("การเชื่อมต่อ")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("เสร็จ") { dismiss() }
                }
            }
        }
        .navigationViewStyle(.stack)
    }

    private func runTest() {
        testing = true
        testResult = nil
        model.testHTTP { result in
            testing = false
            testResult = result
        }
    }
}

private struct HelpRow: View {
    let number: String
    let text: String

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 10) {
            Text(number)
                .font(.footnote.weight(.bold))
                .foregroundColor(.secondary)
            Text(text)
                .font(.callout)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
