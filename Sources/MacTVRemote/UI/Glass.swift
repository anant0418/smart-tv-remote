import AppKit
import SwiftUI

extension View {
    /// Liquid Glass on macOS 26, and a frosted material on earlier versions.
    @ViewBuilder
    func glass<S: Shape>(in shape: S, tint: Color? = nil) -> some View {
        #if compiler(>=6.2)
        if #available(macOS 26.0, *) {
            glassEffect(tint.map { Glass.regular.tint($0) } ?? Glass.regular, in: shape)
        } else {
            frosted(in: shape, tint: tint)
        }
        #else
        frosted(in: shape, tint: tint)
        #endif
    }

    private func frosted<S: Shape>(in shape: S, tint: Color?) -> some View {
        background(shape.fill(tint ?? Color.white.opacity(0.08)))
            .background(.ultraThinMaterial, in: shape)
            .overlay(shape.stroke(Color.white.opacity(0.18), lineWidth: 1))
    }
}

/// A glass button that shrinks slightly when pressed.
struct GlassButtonStyle<S: Shape>: ButtonStyle {
    let shape: S
    var width: CGFloat?
    var height: CGFloat
    var tint: Color?

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .frame(width: width, height: height)
            .padding(.horizontal, width == nil ? 14 : 0)
            .contentShape(shape)
            .glass(in: shape, tint: tint)
            .scaleEffect(configuration.isPressed ? 0.94 : 1)
            .opacity(configuration.isPressed ? 0.75 : 1)
    }
}

extension ButtonStyle where Self == GlassButtonStyle<Capsule> {
    static func pill(width: CGFloat? = 62, height: CGFloat = 44, tint: Color? = nil) -> GlassButtonStyle<Capsule> {
        GlassButtonStyle(shape: Capsule(), width: width, height: height, tint: tint)
    }
}

extension ColorKey {
    var color: Color {
        switch self {
        case .red: return Color(red: 1, green: 0.35, blue: 0.31)
        case .green: return Color(red: 0.24, green: 0.86, blue: 0.42)
        case .yellow: return Color(red: 1, green: 0.84, blue: 0.04)
        case .blue: return Color(red: 0.23, green: 0.61, blue: 1)
        }
    }
}

/// Blurs the desktop and the windows behind this one.
struct WindowGlass: NSViewRepresentable {
    func makeNSView(context: Context) -> NSView { GlassView() }
    func updateNSView(_ view: NSView, context: Context) {}

    private final class GlassView: NSVisualEffectView {
        override func viewDidMoveToWindow() {
            super.viewDidMoveToWindow()
            blendingMode = .behindWindow
            material = .hudWindow
            state = .active
            // The window has a solid color of its own, which would hide the desktop.
            window?.isOpaque = false
            window?.backgroundColor = .clear
            window?.isMovableByWindowBackground = true
        }
    }
}
