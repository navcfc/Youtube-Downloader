import AppKit
import Foundation

enum ToolConfig {
    static let defaultOutputDirectory = ("~/Movies/YouTube-Insight-Builder" as NSString).expandingTildeInPath
    static let formatSelector = "bv*[height<=1080][vcodec^=avc1]+ba[acodec^=mp4a]/b[height<=1080][ext=mp4]"
    static let outputDirectoryPreferenceKey = "outputDirectory"
    static let path = "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"
}

struct TranscriptEntry {
    let start: String
    let end: String
    let text: String
}

final class AppDelegate: NSObject, NSApplicationDelegate {
    private var window: NSWindow!
    private var urlField: NSTextField!
    private var locationField: NSTextField!
    private var progressIndicator: NSProgressIndicator!
    private var progressLabel: NSTextField!
    private var outputView: NSTextView!
    private var statusLabel: NSTextField!
    private var runButton: NSButton!
    private var pasteButton: NSButton!
    private var chooseLocationButton: NSButton!
    private var cancelButton: NSButton!
    private var videoCheckbox: NSButton!
    private var subtitlesCheckbox: NSButton!
    private var audioCheckbox: NSButton!
    private var transcribeCheckbox: NSButton!
    private var notesCheckbox: NSButton!
    private var runningProcess: Process?
    private var outputPipe: Pipe?
    private var activeURL = ""

    private var outputDirectory: String {
        get {
            UserDefaults.standard.string(forKey: ToolConfig.outputDirectoryPreferenceKey)
                ?? ToolConfig.defaultOutputDirectory
        }
        set {
            UserDefaults.standard.set(newValue, forKey: ToolConfig.outputDirectoryPreferenceKey)
        }
    }

    func applicationDidFinishLaunching(_ notification: Notification) {
        buildWindow()
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        true
    }

    private func buildWindow() {
        window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 900, height: 660),
            styleMask: [.titled, .closable, .miniaturizable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.title = "YouTube Insight Builder"
        window.center()
        window.minSize = NSSize(width: 760, height: 540)

        let root = NSStackView()
        root.orientation = .vertical
        root.spacing = 12
        root.edgeInsets = NSEdgeInsets(top: 18, left: 18, bottom: 16, right: 18)
        root.translatesAutoresizingMaskIntoConstraints = false

        let titleLabel = NSTextField(labelWithString: "YouTube Insight Builder")
        titleLabel.font = .boldSystemFont(ofSize: 22)

        let subtitleLabel = NSTextField(labelWithString: "Drop in a YouTube link, pull subtitles or audio, and build timestamped notes for editing or AI review.")
        subtitleLabel.textColor = .secondaryLabelColor

        let header = NSStackView(views: [titleLabel, subtitleLabel])
        header.orientation = .vertical
        header.spacing = 4
        header.alignment = .leading
        root.addArrangedSubview(header)

        urlField = NSTextField()
        urlField.placeholderString = "Paste a YouTube URL here"
        urlField.font = .systemFont(ofSize: 15)

        pasteButton = NSButton(title: "Paste", target: self, action: #selector(pasteURL))
        runButton = NSButton(title: "Run", target: self, action: #selector(startWorkflow))
        runButton.keyEquivalent = "\r"

        let inputRow = NSStackView(views: [urlField, pasteButton, runButton])
        inputRow.orientation = .horizontal
        inputRow.spacing = 8
        inputRow.alignment = .centerY
        urlField.setContentHuggingPriority(.defaultLow, for: .horizontal)
        root.addArrangedSubview(inputRow)

        let locationLabel = NSTextField(labelWithString: "Output location")
        locationLabel.textColor = .secondaryLabelColor

        locationField = NSTextField()
        locationField.stringValue = outputDirectory
        locationField.isEditable = false
        locationField.isSelectable = true
        locationField.lineBreakMode = .byTruncatingMiddle
        locationField.font = .systemFont(ofSize: 13)

        chooseLocationButton = NSButton(title: "Choose...", target: self, action: #selector(chooseLocation))

        let locationRow = NSStackView(views: [locationLabel, locationField, chooseLocationButton])
        locationRow.orientation = .horizontal
        locationRow.spacing = 8
        locationRow.alignment = .centerY
        locationLabel.widthAnchor.constraint(equalToConstant: 118).isActive = true
        locationField.setContentHuggingPriority(.defaultLow, for: .horizontal)
        root.addArrangedSubview(locationRow)

        videoCheckbox = makeCheckbox("Download MP4", state: .off)
        subtitlesCheckbox = makeCheckbox("Download subtitles", state: .on)
        audioCheckbox = makeCheckbox("Download audio", state: .off)
        transcribeCheckbox = makeCheckbox("Transcribe audio if Whisper is installed", state: .off)
        notesCheckbox = makeCheckbox("Generate summary, chapters, quotes, timestamps", state: .on)

        let optionsGrid = NSGridView(views: [
            [videoCheckbox, subtitlesCheckbox],
            [audioCheckbox, transcribeCheckbox],
            [notesCheckbox, NSView()]
        ])
        optionsGrid.rowSpacing = 8
        optionsGrid.columnSpacing = 18
        optionsGrid.xPlacement = .leading
        root.addArrangedSubview(optionsGrid)

        let hintLabel = NSTextField(labelWithString: "Resolve path: download audio, import it into DaVinci Resolve, use Timeline > Create Subtitles from Audio, export SRT, then run notes again in this folder.")
        hintLabel.textColor = .secondaryLabelColor
        hintLabel.lineBreakMode = .byWordWrapping
        root.addArrangedSubview(hintLabel)

        progressIndicator = NSProgressIndicator()
        progressIndicator.minValue = 0
        progressIndicator.maxValue = 100
        progressIndicator.doubleValue = 0
        progressIndicator.isIndeterminate = false
        progressIndicator.style = .bar

        progressLabel = NSTextField(labelWithString: "Progress: 0%")
        progressLabel.textColor = .secondaryLabelColor
        progressLabel.alignment = .right
        progressLabel.widthAnchor.constraint(equalToConstant: 110).isActive = true

        let progressRow = NSStackView(views: [progressIndicator, progressLabel])
        progressRow.orientation = .horizontal
        progressRow.spacing = 10
        progressRow.alignment = .centerY
        progressIndicator.setContentHuggingPriority(.defaultLow, for: .horizontal)
        root.addArrangedSubview(progressRow)

        outputView = NSTextView()
        outputView.isEditable = false
        outputView.font = .monospacedSystemFont(ofSize: 12, weight: .regular)
        outputView.textContainerInset = NSSize(width: 10, height: 10)

        let scrollView = NSScrollView()
        scrollView.borderType = .bezelBorder
        scrollView.hasVerticalScroller = true
        scrollView.documentView = outputView
        scrollView.translatesAutoresizingMaskIntoConstraints = false
        scrollView.heightAnchor.constraint(greaterThanOrEqualToConstant: 310).isActive = true
        root.addArrangedSubview(scrollView)

        statusLabel = NSTextField(labelWithString: "Ready")
        statusLabel.textColor = .secondaryLabelColor

        cancelButton = NSButton(title: "Cancel", target: self, action: #selector(cancelWorkflow))
        cancelButton.isEnabled = false

        let footer = NSStackView(views: [statusLabel, NSView(), cancelButton])
        footer.orientation = .horizontal
        footer.spacing = 8
        footer.alignment = .centerY
        root.addArrangedSubview(footer)

        guard let contentView = window.contentView else { return }
        contentView.addSubview(root)
        NSLayoutConstraint.activate([
            root.leadingAnchor.constraint(equalTo: contentView.leadingAnchor),
            root.trailingAnchor.constraint(equalTo: contentView.trailingAnchor),
            root.topAnchor.constraint(equalTo: contentView.topAnchor),
            root.bottomAnchor.constraint(equalTo: contentView.bottomAnchor)
        ])

        window.makeKeyAndOrderFront(nil)
        urlField.becomeFirstResponder()
    }

    private func makeCheckbox(_ title: String, state: NSControl.StateValue) -> NSButton {
        let checkbox = NSButton(checkboxWithTitle: title, target: nil, action: nil)
        checkbox.state = state
        checkbox.font = .systemFont(ofSize: 13)
        return checkbox
    }

    @objc private func pasteURL() {
        if let clipboardText = NSPasteboard.general.string(forType: .string)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !clipboardText.isEmpty {
            urlField.stringValue = clipboardText
        } else {
            showAlert(title: "Clipboard empty", message: "There is no text to paste.")
        }
    }

    @objc private func chooseLocation() {
        let panel = NSOpenPanel()
        panel.title = "Choose Output Location"
        panel.prompt = "Choose"
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.canCreateDirectories = true
        panel.allowsMultipleSelection = false
        panel.directoryURL = URL(fileURLWithPath: outputDirectory, isDirectory: true)

        panel.beginSheetModal(for: window) { [weak self] response in
            guard response == .OK, let selectedURL = panel.url else { return }
            self?.outputDirectory = selectedURL.path
            self?.locationField.stringValue = selectedURL.path
        }
    }

    @objc private func startWorkflow() {
        let url = urlField.stringValue.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !url.isEmpty else {
            showAlert(title: "Missing URL", message: "Paste a YouTube URL first.")
            return
        }

        guard videoCheckbox.state == .on
                || subtitlesCheckbox.state == .on
                || audioCheckbox.state == .on
                || transcribeCheckbox.state == .on
                || notesCheckbox.state == .on else {
            showAlert(title: "Nothing selected", message: "Choose at least one action.")
            return
        }

        let selectedOutputDirectory = outputDirectory
        do {
            try FileManager.default.createDirectory(
                atPath: selectedOutputDirectory,
                withIntermediateDirectories: true
            )
        } catch {
            showAlert(title: "Folder error", message: "Could not create \(selectedOutputDirectory): \(error.localizedDescription)")
            return
        }

        activeURL = url
        clearOutput()
        appendOutput("Output folder: \(selectedOutputDirectory)\n")
        appendOutput("URL: \(url)\n\n")
        setRunning(true)

        let script = buildWorkflowScript(
            url: url,
            outputDirectory: selectedOutputDirectory,
            downloadVideo: videoCheckbox.state == .on,
            downloadSubtitles: subtitlesCheckbox.state == .on,
            downloadAudio: audioCheckbox.state == .on || transcribeCheckbox.state == .on,
            transcribeAudio: transcribeCheckbox.state == .on
        )

        let process = Process()
        let pipe = Pipe()
        process.executableURL = URL(fileURLWithPath: "/bin/zsh")
        process.arguments = ["-lc", script]
        process.environment = [
            "PATH": ToolConfig.path,
            "HOME": NSHomeDirectory()
        ]
        process.standardOutput = pipe
        process.standardError = pipe

        pipe.fileHandleForReading.readabilityHandler = { [weak self] handle in
            let data = handle.availableData
            guard !data.isEmpty, let text = String(data: data, encoding: .utf8) else { return }
            DispatchQueue.main.async {
                self?.appendOutput(text)
                self?.updateProgress(from: text)
            }
        }

        process.terminationHandler = { [weak self] finishedProcess in
            DispatchQueue.main.async {
                self?.finishWorkflow(exitCode: finishedProcess.terminationStatus)
            }
        }

        do {
            runningProcess = process
            outputPipe = pipe
            try process.run()
        } catch {
            runningProcess = nil
            outputPipe = nil
            pipe.fileHandleForReading.readabilityHandler = nil
            setRunning(false)
            appendOutput("Could not start workflow: \(error.localizedDescription)\n")
            statusLabel.stringValue = "Could not start"
            resetProgress()
        }
    }

    private func buildWorkflowScript(
        url: String,
        outputDirectory: String,
        downloadVideo: Bool,
        downloadSubtitles: Bool,
        downloadAudio: Bool,
        transcribeAudio: Bool
    ) -> String {
        var lines = [
            "set -e",
            "export PATH=\(shellQuote(ToolConfig.path))",
            "outdir=\(shellQuote(outputDirectory))",
            "url=\(shellQuote(url))",
            "mkdir -p \"$outdir\"",
            "cd \"$outdir\"",
            "if ! command -v yt-dlp >/dev/null 2>&1; then",
            "  echo 'Missing dependency: yt-dlp is required.'",
            "  echo 'Install with: brew install yt-dlp ffmpeg'",
            "  exit 127",
            "fi"
        ]

        if downloadSubtitles {
            lines += [
                "echo '[1/4] Downloading available YouTube subtitles...'",
                "yt-dlp --newline --write-subs --write-auto-subs --sub-langs 'en.*,en' --sub-format 'srt/vtt/best' --convert-subs srt --skip-download -P \"$outdir\" \"$url\" || echo 'Subtitle download did not produce a file. Try transcription or Resolve subtitles.'"
            ]
        }

        if downloadAudio {
            lines += [
                "echo '[2/4] Downloading audio for transcription/Resolve...'",
                "yt-dlp --newline -x --audio-format m4a --audio-quality 0 -P \"$outdir\" \"$url\""
            ]
        }

        if transcribeAudio {
            lines += [
                "echo '[3/4] Looking for a local Whisper CLI...'",
                "audio_file=$(find \"$outdir\" -type f \\( -name '*.m4a' -o -name '*.mp3' -o -name '*.wav' -o -name '*.aac' \\) -exec stat -f '%m %N' {} \\; 2>/dev/null | sort -nr | sed -n '1s/^[0-9]* //p')",
                "if [ -z \"$audio_file\" ]; then",
                "  echo 'No audio file found to transcribe.'",
                "elif command -v whisper >/dev/null 2>&1; then",
                "  whisper \"$audio_file\" --model small --language en --output_format srt --output_dir \"$outdir\"",
                "elif command -v whisper-cpp >/dev/null 2>&1; then",
                "  echo 'whisper-cpp is installed, but model paths vary. Run it against:'",
                "  echo \"  $audio_file\"",
                "elif command -v mlx_whisper >/dev/null 2>&1; then",
                "  echo 'mlx_whisper is installed. Run it against:'",
                "  echo \"  $audio_file\"",
                "else",
                "  echo 'No supported local Whisper command found.'",
                "  echo 'Options: pipx install openai-whisper, or create subtitles in DaVinci Resolve and export SRT.'",
                "fi"
            ]
        }

        if downloadVideo {
            lines += [
                "echo '[4/4] Downloading MP4...'",
                "yt-dlp --newline -f \(shellQuote(ToolConfig.formatSelector)) --merge-output-format mp4 -P \"$outdir\" \"$url\""
            ]
        }

        lines.append("echo 'Workflow downloads complete.'")
        return lines.joined(separator: "\n")
    }

    @objc private func cancelWorkflow() {
        if let process = runningProcess, process.isRunning {
            statusLabel.stringValue = "Cancelling..."
            process.terminate()
        }
    }

    private func finishWorkflow(exitCode: Int32) {
        outputPipe?.fileHandleForReading.readabilityHandler = nil
        runningProcess = nil
        outputPipe = nil
        setRunning(false)

        if exitCode == 0 {
            statusLabel.stringValue = "Building notes..."
            setProgress(100)
            if notesCheckbox.state == .on {
                generateNotes()
            }
            statusLabel.stringValue = "Finished"
            appendOutput("\nWorkflow complete.\n")
        } else {
            statusLabel.stringValue = "Stopped with exit code \(exitCode)"
            stopIndeterminateProgress()
        }
    }

    private func generateNotes() {
        let folderURL = URL(fileURLWithPath: outputDirectory, isDirectory: true)
        guard let transcriptURL = newestTranscriptURL(in: folderURL) else {
            appendOutput("\nNo SRT/VTT/TXT transcript found. Download subtitles, transcribe audio, or export an SRT from Resolve, then run Generate notes again.\n")
            return
        }

        do {
            let raw = try String(contentsOf: transcriptURL, encoding: .utf8)
            let entries = parseTranscript(raw)
            guard !entries.isEmpty else {
                appendOutput("\nCould not parse timestamped entries from \(transcriptURL.lastPathComponent).\n")
                return
            }

            let title = baseTitle(from: transcriptURL)
            let markdown = buildNotesMarkdown(title: title, sourceURL: activeURL, transcriptURL: transcriptURL, entries: entries)
            let notesURL = folderURL.appendingPathComponent("\(title)-insights.md")
            try markdown.write(to: notesURL, atomically: true, encoding: .utf8)
            appendOutput("\nGenerated notes: \(notesURL.path)\n")
        } catch {
            appendOutput("\nCould not generate notes: \(error.localizedDescription)\n")
        }
    }

    private func newestTranscriptURL(in folderURL: URL) -> URL? {
        guard let files = try? FileManager.default.contentsOfDirectory(
            at: folderURL,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else {
            return nil
        }

        let transcriptExtensions = Set(["srt", "vtt", "txt"])
        return files
            .filter { transcriptExtensions.contains($0.pathExtension.lowercased()) }
            .sorted {
                let leftDate = ((try? $0.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate) ?? .distantPast
                let rightDate = ((try? $1.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate) ?? .distantPast
                return leftDate > rightDate
            }
            .first
    }

    private func parseTranscript(_ raw: String) -> [TranscriptEntry] {
        let normalized = raw
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
        let blocks = normalized.components(separatedBy: "\n\n")
        var entries: [TranscriptEntry] = []

        for block in blocks {
            let lines = block
                .components(separatedBy: "\n")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty && $0 != "WEBVTT" && !$0.hasPrefix("NOTE") }

            guard let timeLineIndex = lines.firstIndex(where: { $0.contains("-->") }) else { continue }
            let parts = lines[timeLineIndex].components(separatedBy: "-->")
            guard parts.count >= 2 else { continue }

            let start = cleanTimestamp(parts[0])
            let end = cleanTimestamp(parts[1])
            let text = lines
                .dropFirst(timeLineIndex + 1)
                .joined(separator: " ")
                .replacingOccurrences(of: #"<[^>]+>"#, with: "", options: .regularExpression)
                .replacingOccurrences(of: #"&amp;"#, with: "&")
                .replacingOccurrences(of: #"&quot;"#, with: "\"")
                .trimmingCharacters(in: .whitespacesAndNewlines)

            if !text.isEmpty {
                entries.append(TranscriptEntry(start: start, end: end, text: text))
            }
        }

        if entries.isEmpty {
            let lines = normalized
                .components(separatedBy: "\n")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
            entries = lines.enumerated().map { index, line in
                TranscriptEntry(start: "00:\(String(format: "%02d", index))", end: "", text: line)
            }
        }

        return entries
    }

    private func cleanTimestamp(_ value: String) -> String {
        value
            .components(separatedBy: CharacterSet.whitespacesAndNewlines)
            .first?
            .replacingOccurrences(of: ",", with: ".") ?? value
    }

    private func buildNotesMarkdown(title: String, sourceURL: String, transcriptURL: URL, entries: [TranscriptEntry]) -> String {
        let transcriptText = entries.map(\.text).joined(separator: " ")
        let summary = summarize(transcriptText)
        let chapters = buildChapters(entries)
        let quotes = buildQuotes(entries)

        var markdown = "# \(title) Insights\n\n"
        markdown += "Source: \(sourceURL.isEmpty ? "Local transcript" : sourceURL)\n\n"
        markdown += "Transcript file: \(transcriptURL.lastPathComponent)\n\n"
        markdown += "## Summary\n\n\(summary)\n\n"
        markdown += "## Chapters\n\n"
        markdown += chapters.map { "- \($0)" }.joined(separator: "\n")
        markdown += "\n\n## Pull Quotes\n\n"
        markdown += quotes.map { "- \($0)" }.joined(separator: "\n")
        markdown += "\n\n## AI Refinement Prompt\n\n"
        markdown += "Use the timestamped transcript below to produce a concise executive summary, chapter titles, key quotes, topic tags, and any notable timestamps. Preserve timestamps exactly when citing moments.\n\n"
        markdown += "## Timestamped Transcript\n\n"
        markdown += entries.map { "[\($0.start)] \($0.text)" }.joined(separator: "\n")
        markdown += "\n"
        return markdown
    }

    private func summarize(_ text: String) -> String {
        let sentences = text
            .components(separatedBy: CharacterSet(charactersIn: ".!?"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { $0.count > 35 }

        let picked = Array(sentences.prefix(6))
        if picked.isEmpty {
            return "Summary needs a longer transcript. Use the AI prompt below with the full timestamped text."
        }
        return picked.map { "- \($0)." }.joined(separator: "\n")
    }

    private func buildChapters(_ entries: [TranscriptEntry]) -> [String] {
        guard !entries.isEmpty else { return [] }
        let chapterCount = min(8, max(1, entries.count / 18))
        let chapterStride = max(1, entries.count / chapterCount)

        return stride(from: 0, to: entries.count, by: chapterStride).prefix(chapterCount).map { index in
            let entry = entries[index]
            let words = entry.text
                .split(separator: " ")
                .prefix(10)
                .joined(separator: " ")
            return "[\(entry.start)] \(words)"
        }
    }

    private func buildQuotes(_ entries: [TranscriptEntry]) -> [String] {
        entries
            .filter { $0.text.count >= 70 && $0.text.count <= 220 }
            .sorted { $0.text.count > $1.text.count }
            .prefix(8)
            .map { "[\($0.start)] \"\($0.text)\"" }
    }

    private func baseTitle(from url: URL) -> String {
        let filename = url.deletingPathExtension().lastPathComponent
        let cleaned = filename
            .replacingOccurrences(of: ".en", with: "")
            .replacingOccurrences(of: ".orig", with: "")
        return cleaned.isEmpty ? "youtube-video" : cleaned
    }

    private func setRunning(_ isRunning: Bool) {
        urlField.isEnabled = !isRunning
        pasteButton.isEnabled = !isRunning
        chooseLocationButton.isEnabled = !isRunning
        runButton.isEnabled = !isRunning
        videoCheckbox.isEnabled = !isRunning
        subtitlesCheckbox.isEnabled = !isRunning
        audioCheckbox.isEnabled = !isRunning
        transcribeCheckbox.isEnabled = !isRunning
        notesCheckbox.isEnabled = !isRunning
        cancelButton.isEnabled = isRunning
        if isRunning {
            statusLabel.stringValue = "Running..."
            resetProgress()
            progressIndicator.isIndeterminate = true
            progressIndicator.startAnimation(nil)
        }
    }

    private func clearOutput() {
        outputView.string = ""
    }

    private func appendOutput(_ text: String) {
        outputView.textStorage?.append(NSAttributedString(string: text))
        outputView.scrollToEndOfDocument(nil)
    }

    private func updateProgress(from text: String) {
        if let percent = extractDownloadPercent(from: text) {
            setProgress(percent)
        } else if text.contains("[Merger]") || text.contains("Merging formats") {
            setProgress(100)
            progressLabel.stringValue = "Merging..."
        }
    }

    private func extractDownloadPercent(from text: String) -> Double? {
        let pattern = #"(?m)\[download\]\s+([0-9]+(?:\.[0-9]+)?)%"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        let matches = regex.matches(in: text, range: range)
        guard let match = matches.last,
              let percentRange = Range(match.range(at: 1), in: text),
              let percent = Double(text[percentRange]) else {
            return nil
        }
        return percent
    }

    private func setProgress(_ percent: Double) {
        let clampedPercent = min(max(percent, 0), 100)
        stopIndeterminateProgress()
        progressIndicator.doubleValue = clampedPercent
        progressLabel.stringValue = String(format: "Progress: %.1f%%", clampedPercent)
    }

    private func resetProgress() {
        stopIndeterminateProgress()
        progressIndicator.doubleValue = 0
        progressLabel.stringValue = "Progress: 0%"
    }

    private func stopIndeterminateProgress() {
        if progressIndicator.isIndeterminate {
            progressIndicator.stopAnimation(nil)
            progressIndicator.isIndeterminate = false
        }
    }

    private func showAlert(title: String, message: String) {
        let alert = NSAlert()
        alert.messageText = title
        alert.informativeText = message
        alert.alertStyle = .informational
        alert.beginSheetModal(for: window)
    }

    private func shellQuote(_ value: String) -> String {
        "'" + value.replacingOccurrences(of: "'", with: "'\\''") + "'"
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()

app.setActivationPolicy(.regular)
app.delegate = delegate
app.run()
