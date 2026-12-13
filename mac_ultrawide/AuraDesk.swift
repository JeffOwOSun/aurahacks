import CoreGraphics
import CoreMedia
import CoreVideo
import Darwin
import Foundation
import ScreenCaptureKit
import VideoToolbox

// MARK: - Spec & CLI Parsing

struct MonitorSpec {
    let index: Int
    let width: Int
    let height: Int
    let fps: Int
    let port: UInt16
    let bitrateMbps: Int
    let hiDPI: Bool
    let mirrorMain: Bool
}

struct AppOptions {
    var host: String = "127.0.0.1"
    var basePort: UInt16 = 19850
    var fps: Int = 60
    var bitrateMbps: Int = 14
    var hiDPI: Bool = false
    var mirrorMain: Bool = false
    var specs: [(Int, Int)] = []
}

func printUsage() {
    print("""
    AuraDesk — Pure Self-Compiled macOS Ultrawide & Multi-Monitor Streamer for XREAL Aura
    Zero third-party binaries · Zero installers · Zero sudo · Hardware VideoToolbox H.264

    Usage:
      AuraDesk [preset | WxH ...] [options]

    Presets:
      ultrawide       1x 3440x1440 (21:9 ultrawide)              -> :19850
      wide            1x 2560x1080 (21:9 crisp text)             -> :19850
      superwide       1x 3840x1080 (32:9 dual-1080p)             -> :19850
      dual            2x 1920x1080 independent virtual monitors  -> :19850, :19851
      triple          3x 1920x1080 independent virtual monitors  -> :19850, :19851, :19852
      mirror          Mirror existing Mac main display           -> :19850
      WxH [WxH ...]   Custom sizes, e.g. 2560x1080 1920x1080

    Options:
      --host <ip>       Target host (default: 127.0.0.1 via 'adb forward'; or Puck Wi-Fi IP)
      --port <n>        Base TCP port (default: 19850)
      --fps <n>         Target frame rate (default: 60)
      --bitrate <mbps>  H.264 bitrate per monitor in Mbps (default: 14)
      --hidpi           Enable HiDPI logical scaling on virtual display
      -h, --help        Show this help
    """)
}

func parseArgs() -> AppOptions {
    var opt = AppOptions()
    let args = Array(CommandLine.arguments.dropFirst())
    var i = 0
    while i < args.count {
        let a = args[i]
        switch a {
        case "-h", "--help":
            printUsage()
            exit(0)
        case "--host":
            i += 1
            if i < args.count { opt.host = args[i] }
        case "--port":
            i += 1
            if i < args.count, let p = UInt16(args[i]) { opt.basePort = p }
        case "--fps":
            i += 1
            if i < args.count, let f = Int(args[i]), f >= 15 && f <= 90 { opt.fps = f }
        case "--bitrate":
            i += 1
            if i < args.count, let b = Int(args[i]), b >= 2 && b <= 50 { opt.bitrateMbps = b }
        case "--hidpi":
            opt.hiDPI = true
        case "ultrawide":
            opt.specs.append((3440, 1440))
        case "wide":
            opt.specs.append((2560, 1080))
        case "superwide":
            opt.specs.append((3840, 1080))
        case "dual":
            opt.specs.append((1920, 1080))
            opt.specs.append((1920, 1080))
        case "triple":
            opt.specs.append((1920, 1080))
            opt.specs.append((1920, 1080))
            opt.specs.append((1920, 1080))
        case "mirror":
            opt.mirrorMain = true
            opt.specs.append((1920, 1080))
        default:
            let parts = a.lowercased().split(separator: "x")
            if parts.count == 2, let w = Int(parts[0]), let h = Int(parts[1]), w >= 640, h >= 480 {
                // Ensure even dimensions for YUV420 H.264
                opt.specs.append((w & ~1, h & ~1))
            } else {
                fputs("Unknown argument: \(a)\n", stderr)
                printUsage()
                exit(1)
            }
        }
        i += 1
    }
    if opt.specs.isEmpty {
        opt.specs = [(2560, 1080)]
    }
    return opt
}

// MARK: - POSIX TCP Sender with Auto-Reconnect

final class FrameSender {
    private let host: String
    private let port: UInt16
    private let lock = NSLock()
    private var fd: Int32 = -1
    private var lastConnectAttempt: TimeInterval = 0
    private var needsKeyframe: Bool = true

    init(host: String, port: UInt16) {
        self.host = host
        self.port = port
    }

    var isConnected: Bool {
        lock.lock()
        defer { lock.unlock() }
        return fd >= 0
    }

    func consumeKeyframeRequest() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let v = needsKeyframe
        needsKeyframe = false
        return v
    }

    func ensureConnected() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if fd >= 0 { return true }
        let now = Date().timeIntervalSinceReferenceDate
        if now - lastConnectAttempt < 1.0 { return false }
        lastConnectAttempt = now

        let sock = Darwin.socket(AF_INET, SOCK_STREAM, 0)
        if sock < 0 { return false }

        var one: Int32 = 1
        setsockopt(sock, IPPROTO_TCP, TCP_NODELAY, &one, socklen_t(MemoryLayout<Int32>.size))
        setsockopt(sock, SOL_SOCKET, SO_NOSIGPIPE, &one, socklen_t(MemoryLayout<Int32>.size))
        var sndBuf: Int32 = 1024 * 1024
        setsockopt(sock, SOL_SOCKET, SO_SNDBUF, &sndBuf, socklen_t(MemoryLayout<Int32>.size))

        var tv = timeval(tv_sec: 2, tv_usec: 0)
        setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))

        var addr = sockaddr_in()
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_port = port.bigEndian
        if inet_pton(AF_INET, host, &addr.sin_addr) != 1 {
            Darwin.close(sock)
            return false
        }

        let rc = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.connect(sock, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        if rc != 0 {
            Darwin.close(sock)
            return false
        }
        fd = sock
        needsKeyframe = true
        print("[AuraDesk :\(port)] Connected to \(host):\(port)")
        return true
    }

    func sendFrame(width: Int, height: Int, isKey: Bool, payload: Data) {
        guard ensureConnected() else { return }
        lock.lock()
        let curFd = fd
        lock.unlock()
        guard curFd >= 0 else { return }

        var hdr = Data(capacity: 16)
        var magic = UInt32(0x41555244).bigEndian // "AURD"
        var w = UInt16(width).bigEndian
        var h = UInt16(height).bigEndian
        var flags = UInt16(isKey ? 1 : 0).bigEndian
        var res = UInt16(0).bigEndian
        var len = UInt32(payload.count).bigEndian
        withUnsafeBytes(of: &magic) { hdr.append(contentsOf: $0) }
        withUnsafeBytes(of: &w) { hdr.append(contentsOf: $0) }
        withUnsafeBytes(of: &h) { hdr.append(contentsOf: $0) }
        withUnsafeBytes(of: &flags) { hdr.append(contentsOf: $0) }
        withUnsafeBytes(of: &res) { hdr.append(contentsOf: $0) }
        withUnsafeBytes(of: &len) { hdr.append(contentsOf: $0) }

        if !writeAll(curFd, data: hdr) || !writeAll(curFd, data: payload) {
            print("[AuraDesk :\(port)] Disconnected; waiting for receiver to reconnect...")
            close()
        }
    }

    private func writeAll(_ sock: Int32, data: Data) -> Bool {
        return data.withUnsafeBytes { rawBuf -> Bool in
            guard let base = rawBuf.baseAddress else { return true }
            var sent = 0
            let total = data.count
            while sent < total {
                let n = Darwin.send(sock, base.advanced(by: sent), total - sent, 0)
                if n <= 0 {
                    if n < 0 && errno == EINTR { continue }
                    return false
                }
                sent += n
            }
            return true
        }
    }

    func close() {
        lock.lock()
        if fd >= 0 {
            Darwin.close(fd)
            fd = -1
        }
        lock.unlock()
    }
}

// MARK: - Hardware VideoToolbox H.264 Encoder (Annex-B)

final class H264Encoder {
    private let width: Int
    private let height: Int
    private let fps: Int
    private let bitrateBps: Int
    private let sender: FrameSender
    private var session: VTCompressionSession?

    init?(width: Int, height: Int, fps: Int, bitrateMbps: Int, sender: FrameSender) {
        self.width = width
        self.height = height
        self.fps = fps
        self.bitrateBps = bitrateMbps * 1_000_000
        self.sender = sender

        let selfPtr = Unmanaged.passUnretained(self).toOpaque()
        var sess: VTCompressionSession?
        let status = VTCompressionSessionCreate(
            allocator: kCFAllocatorDefault,
            width: Int32(width),
            height: Int32(height),
            codecType: kCMVideoCodecType_H264,
            encoderSpecification: nil,
            imageBufferAttributes: nil,
            compressedDataAllocator: nil,
            outputCallback: h264OutputCallback,
            refcon: selfPtr,
            compressionSessionOut: &sess
        )
        guard status == noErr, let s = sess else {
            fputs("[AuraDesk] VTCompressionSessionCreate failed: \(status)\n", stderr)
            return nil
        }
        self.session = s

        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameInterval, value: NSNumber(value: fps))
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameIntervalDuration, value: NSNumber(value: 1.0))
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: NSNumber(value: fps))
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: NSNumber(value: bitrateBps))
        let limits: [NSNumber] = [NSNumber(value: (bitrateBps / 8) * 2), NSNumber(value: 1)]
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_DataRateLimits, value: limits as CFArray)
        VTCompressionSessionPrepareToEncodeFrames(s)
    }

    func encode(pixelBuffer: CVPixelBuffer, pts: CMTime) {
        guard let s = session else { return }
        guard sender.ensureConnected() else { return }
        var props: CFDictionary? = nil
        if sender.consumeKeyframeRequest() {
            props = [kVTEncodeFrameOptionKey_ForceKeyFrame: kCFBooleanTrue] as CFDictionary
        }
        VTCompressionSessionEncodeFrame(
            s,
            imageBuffer: pixelBuffer,
            presentationTimeStamp: pts,
            duration: CMTime(value: 1, timescale: CMTimeScale(fps)),
            frameProperties: props,
            sourceFrameRefcon: nil,
            infoFlagsOut: nil
        )
    }

    fileprivate func handleEncodedSample(_ sampleBuffer: CMSampleBuffer) {
        guard CMSampleBufferDataIsReady(sampleBuffer),
              let dataBuf = CMSampleBufferGetDataBuffer(sampleBuffer) else { return }

        var isKey = true
        if let arr = CMSampleBufferGetSampleAttachmentsArray(sampleBuffer, createIfNecessary: false) as? [[CFString: Any]],
           let first = arr.first,
           let notSync = first[kCMSampleAttachmentKey_NotSync] as? Bool {
            isKey = !notSync
        }

        let startCode: [UInt8] = [0x00, 0x00, 0x00, 0x01]
        var annexB = Data()

        // Prepend SPS + PPS before every IDR keyframe for instant decoder sync
        if isKey, let fmt = CMSampleBufferGetFormatDescription(sampleBuffer) {
            var paramCount: Int = 0
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
                fmt, parameterSetIndex: 0, parameterSetPointerOut: nil,
                parameterSetSizeOut: nil, parameterSetCountOut: &paramCount, nalUnitHeaderLengthOut: nil
            )
            for idx in 0..<paramCount {
                var ptr: UnsafePointer<UInt8>?
                var size: Int = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
                    fmt, parameterSetIndex: idx, parameterSetPointerOut: &ptr,
                    parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil
                ) == noErr, let p = ptr, size > 0 {
                    annexB.append(contentsOf: startCode)
                    annexB.append(p, count: size)
                }
            }
        }

        var totalLen = 0
        var dataPtr: UnsafeMutablePointer<Int8>?
        guard CMBlockBufferGetDataPointer(
            dataBuf, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &totalLen, dataPointerOut: &dataPtr
        ) == noErr, let base = dataPtr else { return }

        var offset = 0
        while offset + 4 <= totalLen {
            var naluLenBE: UInt32 = 0
            memcpy(&naluLenBE, base.advanced(by: offset), 4)
            let naluLen = Int(UInt32(bigEndian: naluLenBE))
            offset += 4
            if naluLen <= 0 || offset + naluLen > totalLen { break }
            annexB.append(contentsOf: startCode)
            base.advanced(by: offset).withMemoryRebound(to: UInt8.self, capacity: naluLen) { uptr in
                annexB.append(uptr, count: naluLen)
            }
            offset += naluLen
        }

        if !annexB.isEmpty {
            sender.sendFrame(width: width, height: height, isKey: isKey, payload: annexB)
        }
    }

    func stop() {
        if let s = session {
            VTCompressionSessionInvalidate(s)
            session = nil
        }
    }
}

private func h264OutputCallback(
    outputCallbackRefCon: UnsafeMutableRawPointer?,
    sourceFrameRefCon: UnsafeMutableRawPointer?,
    status: OSStatus,
    infoFlags: VTEncodeInfoFlags,
    sampleBuffer: CMSampleBuffer?
) {
    guard status == noErr, let sb = sampleBuffer, let ref = outputCallbackRefCon else { return }
    let encoder = Unmanaged<H264Encoder>.fromOpaque(ref).takeUnretainedValue()
    encoder.handleEncodedSample(sb)
}

// MARK: - Virtual Monitor Session (CGVirtualDisplay + ScreenCaptureKit)

final class VirtualMonitorSession: NSObject, SCStreamOutput, SCStreamDelegate {
    let spec: MonitorSpec
    private let queue: DispatchQueue
    private var virtualDisplay: CGVirtualDisplay?
    private var displayID: CGDirectDisplayID = 0
    private let sender: FrameSender
    private var encoder: H264Encoder?
    private var stream: SCStream?

    init(spec: MonitorSpec, host: String) {
        self.spec = spec
        self.queue = DispatchQueue(label: "com.xreal.auradesk.mon\(spec.index)", qos: .userInteractive)
        self.sender = FrameSender(host: host, port: spec.port)
        super.init()
    }

    func createDisplayIfNeeded() -> Bool {
        if spec.mirrorMain {
            displayID = CGMainDisplayID()
            print("[AuraDesk #\(spec.index)] Mirroring main display id=\(displayID) -> :\(spec.port)")
            return true
        }

        let desc = CGVirtualDisplayDescriptor()
        desc.queue = queue
        desc.name = "XREAL Aura \(spec.index) (\(spec.width)x\(spec.height))"
        desc.maxPixelsWide = UInt32(spec.hiDPI ? spec.width * 2 : spec.width)
        desc.maxPixelsHigh = UInt32(spec.hiDPI ? spec.height * 2 : spec.height)
        // Physical size ~27-34" equivalent at ~110 PPI for crisp macOS font sizing
        desc.sizeInMillimeters = CGSize(width: Double(spec.width) * 0.23, height: Double(spec.height) * 0.23)
        desc.vendorID = 0x5852 // "XR"
        desc.productID = UInt32(0xA000 + spec.index)
        desc.serialNum = UInt32(1000 + spec.index)
        desc.redPrimary = CGPoint(x: 0.64, y: 0.33)
        desc.greenPrimary = CGPoint(x: 0.30, y: 0.60)
        desc.bluePrimary = CGPoint(x: 0.15, y: 0.06)
        desc.whitePoint = CGPoint(x: 0.3127, y: 0.3290)
        desc.terminationHandler = { _, err in
            if let err = err {
                fputs("[AuraDesk #\(self.spec.index)] Display terminated: \(err)\n", stderr)
            }
        }

        guard let vd = CGVirtualDisplay(descriptor: desc) else {
            fputs("[AuraDesk #\(spec.index)] Failed to create CGVirtualDisplay\n", stderr)
            return false
        }

        let settings = CGVirtualDisplaySettings()
        settings.hiDPI = spec.hiDPI ? 1 : 0
        var modes: [CGVirtualDisplayMode] = [
            CGVirtualDisplayMode(width: UInt32(spec.width), height: UInt32(spec.height), refreshRate: Double(spec.fps))
        ]
        if spec.hiDPI {
            modes.append(CGVirtualDisplayMode(width: UInt32(spec.width / 2), height: UInt32(spec.height / 2), refreshRate: Double(spec.fps)))
        }
        settings.modes = modes
        guard vd.apply(settings) else {
            fputs("[AuraDesk #\(spec.index)] Failed to apply display settings \(spec.width)x\(spec.height)\n", stderr)
            return false
        }

        self.virtualDisplay = vd
        self.displayID = vd.displayID
        print("[AuraDesk #\(spec.index)] Created virtual display id=\(displayID) (\(spec.width)x\(spec.height) @ \(spec.fps)Hz, hiDPI=\(spec.hiDPI)) -> :\(spec.port)")
        return true
    }

    func startCapture() async throws {
        var targetDisplay: SCDisplay?
        for _ in 0..<15 {
            let content = try await SCShareableContent.excludingDesktopWindows(false, onScreenWindowsOnly: false)
            if let found = content.displays.first(where: { $0.displayID == displayID }) {
                targetDisplay = found
                break
            }
            try await Task.sleep(nanoseconds: 200_000_000)
        }
        guard let scDisplay = targetDisplay else {
            throw NSError(domain: "AuraDesk", code: 2, userInfo: [
                NSLocalizedDescriptionKey: "Virtual display \(displayID) did not appear in ScreenCaptureKit. Grant Screen Recording permission to Terminal."
            ])
        }

        let encW = spec.mirrorMain ? (Int(scDisplay.width) & ~1) : spec.width
        let encH = spec.mirrorMain ? (Int(scDisplay.height) & ~1) : spec.height
        guard let enc = H264Encoder(width: encW, height: encH, fps: spec.fps, bitrateMbps: spec.bitrateMbps, sender: sender) else {
            throw NSError(domain: "AuraDesk", code: 3, userInfo: [NSLocalizedDescriptionKey: "Failed to initialize VideoToolbox H.264 encoder"])
        }
        self.encoder = enc

        let filter = SCContentFilter(display: scDisplay, excludingWindows: [])
        let cfg = SCStreamConfiguration()
        cfg.width = encW
        cfg.height = encH
        cfg.minimumFrameInterval = CMTime(value: 1, timescale: CMTimeScale(spec.fps))
        cfg.pixelFormat = kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange
        cfg.queueDepth = 3
        cfg.showsCursor = true

        let st = SCStream(filter: filter, configuration: cfg, delegate: self)
        try st.addStreamOutput(self, type: .screen, sampleHandlerQueue: queue)
        try await st.startCapture()
        self.stream = st
        print("[AuraDesk #\(spec.index)] Streaming \(encW)x\(encH) @ \(spec.fps)fps (\(spec.bitrateMbps) Mbps H.264) -> :\(spec.port)")
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .screen,
              CMSampleBufferIsValid(sampleBuffer),
              let pixelBuffer = CMSampleBufferGetImageBuffer(sampleBuffer) else { return }
        let pts = CMSampleBufferGetPresentationTimeStamp(sampleBuffer)
        encoder?.encode(pixelBuffer: pixelBuffer, pts: pts)
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        fputs("[AuraDesk #\(spec.index)] Capture stopped: \(error.localizedDescription)\n", stderr)
    }

    func stop() {
        if let st = stream {
            let sem = DispatchSemaphore(value: 0)
            st.stopCapture { _ in sem.signal() }
            _ = sem.wait(timeout: .now() + 1.0)
            stream = nil
        }
        encoder?.stop()
        encoder = nil
        sender.close()
        virtualDisplay = nil
    }
}

// MARK: - Entry Point

let options = parseArgs()
var sessions: [VirtualMonitorSession] = []

for (idx, (w, h)) in options.specs.enumerated() {
    let spec = MonitorSpec(
        index: idx + 1,
        width: w,
        height: h,
        fps: options.fps,
        port: options.basePort + UInt16(idx),
        bitrateMbps: options.bitrateMbps,
        hiDPI: options.hiDPI,
        mirrorMain: options.mirrorMain
    )
    let s = VirtualMonitorSession(spec: spec, host: options.host)
    if !s.createDisplayIfNeeded() {
        for prev in sessions { prev.stop() }
        exit(1)
    }
    sessions.append(s)
}

func cleanupAndExit(_ sig: Int32) {
    print("\n[AuraDesk] Stopping virtual displays cleanly...")
    for s in sessions { s.stop() }
    exit(0)
}

signal(SIGINT, SIG_IGN)
signal(SIGTERM, SIG_IGN)
let sigIntSrc = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
sigIntSrc.setEventHandler { cleanupAndExit(SIGINT) }
sigIntSrc.resume()
let sigTermSrc = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
sigTermSrc.setEventHandler { cleanupAndExit(SIGTERM) }
sigTermSrc.resume()

Task {
    // Allow macOS WindowServer a brief moment to register new virtual displays
    try? await Task.sleep(nanoseconds: 500_000_000)
    for s in sessions {
        do {
            try await s.startCapture()
        } catch {
            fputs("[AuraDesk] Error starting monitor #\(s.spec.index): \(error.localizedDescription)\n", stderr)
            cleanupAndExit(1)
        }
    }
    print("[AuraDesk] Ready! Open AuraHacks -> Section 7 on your XREAL Aura Puck to view. Press Ctrl+C to stop.")
}

dispatchMain()
