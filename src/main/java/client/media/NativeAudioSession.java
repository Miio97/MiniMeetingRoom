package client.media;

import dev.onvoid.webrtc.*;
import dev.onvoid.webrtc.media.*;
import dev.onvoid.webrtc.media.audio.*;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** A single capture endpoint feeds both the outgoing WebRTC track and local recording. */
public final class NativeAudioSession implements AutoCloseable {
    private final AudioDeviceModuleBase audio;
    private final PeerConnectionFactory factory;
    private final CustomAudioSource source;
    private final AudioTrack track;
    private final Set<Peer> peers = ConcurrentHashMap.newKeySet();
    private VideoCallController.Signaling signaling;

    NativeAudioSession ice(VideoCallController.Signaling signaling) {
        this.signaling = signaling;
        return this;
    }

    private final AtomicBoolean closed = new AtomicBoolean();
    private final boolean physicalPlayback;
    private final AudioDevice playbackDevice;
    private boolean playbackStarted;
    private final MicrophoneCapture microphoneInput;

    public NativeAudioSession(
            boolean headless, boolean capture, AudioDevice microphone, AudioDevice speaker) {
        this(headless, capture, microphone, speaker, null);
    }

    NativeAudioSession(boolean headless, boolean capture, AudioDevice microphone,
                       AudioDevice speaker, AudioRecorder inputDevice) {
        this(
                headless,
                capture,
                microphone,
                speaker,
                inputDevice,
                HarmoChronoFilter::new,
                MicrophoneCapture.DEFAULT_OVERLOAD_BUDGET_MS,
                MicrophoneCapture.DEFAULT_CONSECUTIVE_OVERLOAD_LIMIT,
                MicrophoneCapture.DEFAULT_HARD_TIMEOUT_MS,
                MicrophoneCapture.DEFAULT_QUEUE_CAPACITY);
    }

    NativeAudioSession(
            boolean headless,
            boolean capture,
            AudioDevice microphone,
            AudioDevice speaker,
            AudioRecorder inputDevice,
            MicrophoneCapture.AiFilterFactory aiFilterFactory,
            double overloadBudgetMs,
            int consecutiveOverloadLimit,
            long hardTimeoutMs,
            int queueCapacity) {
        // The factory must not open another mic. Local device tracks do not expose
        // the captured PCM through a remote AudioTrackSink.
        AudioDeviceModuleBase adm = new HeadlessAudioDeviceModule();
        PeerConnectionFactory created = null;
        CustomAudioSource input = null;
        AudioTrack local = null;
        AudioDevice output = null;
        try {
            created = new PeerConnectionFactory(adm);
            if (!headless && capture && inputDevice == null) {
                AudioDevice selected =
                        microphone != null
                                ? microphone
                                : MediaDevices.getDefaultAudioCaptureDevice();
                if (selected == null) throw new IllegalStateException("MICROPHONE_OPEN_FAILED");
                inputDevice = new AudioRecorder();
                inputDevice.setAudioDevice(selected);
            }
            if (!headless && !capture) {
                AudioDevice selected =
                        speaker != null ? speaker : MediaDevices.getDefaultAudioRenderDevice();
                if (selected == null) throw new IllegalStateException("AUDIO_OUTPUT_FAILED");
                output = selected;
                adm.setPlayoutDevice(selected);
            }
            input = new CustomAudioSource();
            local =
                    created.createAudioTrack(
                            capture ? "microphone" : "receive-audio-anchor", input);
        } catch (RuntimeException | Error failure) {
            if (local != null) local.dispose();
            if (input != null) input.dispose();
            if (created != null) created.dispose();
            adm.dispose();
            throw failure;
        }
        audio = adm;
        factory = created;
        source = input;
        track = local;
        physicalPlayback = !headless && !capture;
        microphoneInput =
                inputDevice == null
                        ? null
                        : new MicrophoneCapture(
                                inputDevice,
                                this::push,
                                aiFilterFactory,
                                overloadBudgetMs,
                                consecutiveOverloadLimit,
                                hardTimeoutMs,
                                queueCapacity);
        playbackDevice = output;
    }

    public void aiNoiseSuppression(boolean enabled) {
        if (microphoneInput != null) microphoneInput.aiNoiseSuppression(enabled);
    }

    boolean aiFallbackActive() {
        return microphoneInput != null && microphoneInput.aiFallbackActive();
    }

    public Peer publisher() {
        return new Peer(track, true, (data, bits, rate, channels, frames) -> {});
    }

    public Peer subscriber(java.util.function.LongConsumer received) {
        return new Peer(
                track, false, (data, bits, rate, channels, frames) -> received.accept(frames));
    }

    volatile java.util.function.Consumer<byte[]> voiceInput;

    public void push(byte[] pcm) {
        pushPcm(pcm, 1);
    }

    public void pushSystemAudio(byte[] pcm) {
        if (pcm.length != 1920) throw new IllegalArgumentException("SYSTEM_AUDIO_FAILED");
        pushPcm(pcm, 2);
    }

    private void pushPcm(byte[] pcm, int channels) {
        if (closed.get()) return;
        for (Peer peer : peers) {
            if (peer.sending && !peer.inputPaused && !peer.closing.get()) {
                source.pushAudio(pcm, 16, 48000, channels, 480);
                var listener = voiceInput;
                if (channels == 1 && listener != null) listener.accept(pcm);
                client.recording.RecordingAudio.offer(this, pcm, 16, 48000, channels, 480, 1.0);
                return;
            }
        }
    }

    public final class Peer implements PeerConnectionObserver, AutoCloseable, DirectMedia.Peer {
        private final RTCPeerConnection connection;
        private final AudioTrackSink binding;
        private final AtomicBoolean closing = new AtomicBoolean();
        private final CompletableFuture<Void> gathered = new CompletableFuture<>();
        private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
        private final List<RTCRtpReceiver> receivers = new CopyOnWriteArrayList<>();
        private final Object trackLifecycle = new Object();
        private final Object statsLifecycle = new Object();
        private volatile AudioTrack remote;
        private volatile RTCPeerConnectionState state = RTCPeerConnectionState.NEW;
        private final boolean sending;
        private RTCRtpSender sender;
        private volatile boolean inputPaused;
        private volatile boolean presentationPaused;
        volatile AudioTrackSink voiceOutput;
        volatile java.util.function.BooleanSupplier silenceLive;
        private volatile double gain = 1.0;
        private SourceDataLine playbackLine;
        private int playbackRate, playbackChannels;

        public void volume(double gain) {
            this.gain = Double.isFinite(gain) ? Math.max(0.0, Math.min(2.0, gain)) : 1.0;
        }

        public void pausePresentation(boolean paused) {
            if (presentationPaused != paused) rtpWatchdog.reset(System.nanoTime());
            presentationPaused = paused;
        }

        public boolean presentationPaused() {
            return presentationPaused;
        }

        private final AudioRtpWatchdog rtpWatchdog = new AudioRtpWatchdog(System.nanoTime());

        private Peer(AudioTrack track, boolean publisher, AudioTrackSink sink) {
            if (closed.get()) throw new IllegalStateException("VIDEO_OWNER_CLOSED");

            this.binding =
                    (data, bits, rate, channels, frames) -> {
                        var listener = voiceOutput;
                        if (!closing.get() && listener != null && frames > 0)
                            listener.onData(data, bits, rate, channels, frames);
                        if (!closing.get() && !presentationPaused && frames > 0) {
                            if (!publisher) client.recording.RecordingAudio.offer(this, data, bits, rate, channels, frames, gain);
                            sink.onData(data, bits, rate, channels, frames);
                            var muted = silenceLive;
                            if (physicalPlayback && !publisher && (muted == null || !muted.getAsBoolean())) {
                                writeScaledPcm(data, bits, rate, channels, frames);
                            }
                        }
                    };
            sending = publisher;
            connection = factory.createPeerConnection(DirectMedia.configuration(signaling), this);
            if (connection == null) throw new IllegalStateException("VIDEO_PEER_FAILED");
            try {
                RTCRtpTransceiverInit init = new RTCRtpTransceiverInit();
                init.direction =
                        publisher
                                ? RTCRtpTransceiverDirection.SEND_ONLY
                                : RTCRtpTransceiverDirection.RECV_ONLY;
                if (publisher) {
                    RTCRtpEncodingParameters encoding = new RTCRtpEncodingParameters();
                    encoding.active = true;
                    encoding.maxBitrate = 64000;
                    init.sendEncodings = List.of(encoding);
                }
                RTCRtpTransceiver transceiver = connection.addTransceiver(track, init);
                try {
                    if (publisher) sender = transceiver.getSender();
                    transceiver.setCodecPreferences(
                            factory.getRtpSenderCapabilities(MediaType.AUDIO).getCodecs().stream()
                                    .filter(codec -> "opus".equalsIgnoreCase(codec.getName()))
                                    .toList());
                } finally {
                    transceiver.dispose();
                }

                peers.add(this);
            } catch (RuntimeException failure) {
                connection.close();
                if (sender != null) sender.dispose();
                throw failure;
            }
        }

        public boolean failed() {
            return state == RTCPeerConnectionState.FAILED || state == RTCPeerConnectionState.CLOSED;
        }

        public boolean connected() {
            return state == RTCPeerConnectionState.CONNECTED;
        }

        /** Stop the recording device as well as detaching its RTP sender. */
        public void pauseInput() {
            synchronized (statsLifecycle) {
                if (!sending || closing.get() || inputPaused) return;
                inputPaused = true;
                if (microphoneInput != null) microphoneInput.stop();
                sender.replaceTrack(null);
            }
        }

        public void resumeInput() {
            synchronized (statsLifecycle) {
                if (!sending || closing.get() || !inputPaused)
                    throw new IllegalStateException("AUDIO_REUSE_UNAVAILABLE");
                sender.replaceTrack(track);
                inputPaused = false;
                if (microphoneInput != null) microphoneInput.start();
                rtpWatchdog.reset(System.nanoTime());
            }
        }

        public boolean stalled() {
            if (presentationPaused || inputPaused) return false;
            statsAsync()
                    .thenAccept(
                            report -> {
                                if (report == null || closing.get()) return;
                                long packets = 0;
                                boolean found = false;
                                for (var stat : report.getStats().values()) {
                                    if (stat.getType()
                                            != (sending
                                                    ? RTCStatsType.OUTBOUND_RTP
                                                    : RTCStatsType.INBOUND_RTP)) continue;
                                    var count =
                                            stat.getAttributes()
                                                    .get(
                                                            sending
                                                                    ? "packetsSent"
                                                                    : "packetsReceived");
                                    if (count instanceof Number n) {
                                        packets += n.longValue();
                                        found = true;
                                    }
                                }
                                if (found) rtpWatchdog.observe(packets, System.nanoTime());
                            });
            return rtpWatchdog.stalled(System.nanoTime());
        }

        @Override
        public void onIceCandidate(RTCIceCandidate candidate) {}

        @Override
        public void onIceGatheringChange(RTCIceGatheringState value) {
            if (value == RTCIceGatheringState.COMPLETE) gathered.complete(null);
        }

        @Override
        public void onConnectionChange(RTCPeerConnectionState value) {
            state = value;
        }

        @Override
        public void onTrack(RTCRtpTransceiver transceiver) {
            try {
                synchronized (trackLifecycle) {
                    if (closing.get()) return;
                    RTCRtpReceiver receiver = transceiver.getReceiver();
                    receivers.add(receiver);
                    if (receiver.getTrack() instanceof AudioTrack audioTrack && remote == null) {
                        remote = audioTrack;
                        audioTrack.addSink(binding);
                        // Device lifecycle runs on the audio owner after SDP completes.
                    }
                }
            } finally {
                transceiver.dispose();
            }
        }

        @Override
        public void onAddTrack(RTCRtpReceiver receiver, MediaStream[] streams) {
            receiver.dispose();
        }

        @Override
        public void onRemoveTrack(RTCRtpReceiver receiver) {
            receiver.dispose();
        }

        public String offer() throws Exception { return describe(false); }

        public String accept(String sdp) throws Exception {
            set(new RTCSessionDescription(RTCSdpType.OFFER, sdp), true);
            String answer = describe(true);
            if (physicalPlayback) playbackStarted = true;
            return answer;
        }

        private String describe(boolean answering) throws Exception {
            CompletableFuture<RTCSessionDescription> offer = new CompletableFuture<>();
            pending.add(offer);
            var observer = new CreateSessionDescriptionObserver() {
                        public void onSuccess(RTCSessionDescription value) {
                            offer.complete(value);
                        }

                        public void onFailure(String ignored) {
                            offer.completeExceptionally(
                                    new IllegalStateException("VIDEO_OFFER_FAILED"));
                        }
                    };
            if (answering) connection.createAnswer(new RTCAnswerOptions(), observer);
            else connection.createOffer(new RTCOfferOptions(), observer);
            try {
                set(offer.get(10, TimeUnit.SECONDS), false);
                return DirectMedia.description(connection, gathered);
            } finally {
                pending.remove(offer);
            }
        }

        public void answer(String sdp) throws Exception {
            set(new RTCSessionDescription(RTCSdpType.ANSWER, sdp), true);
            synchronized (statsLifecycle) {
                if (sending && microphoneInput != null && !closing.get() && !inputPaused)
                    microphoneInput.start();
            }
            if (!sending && physicalPlayback && !playbackStarted) {
                playbackStarted = true;
            }
        }

        private void writeScaledPcm(byte[] data, int bits, int rate, int channels, int frames) {
            if (bits != 16 || data == null) return;
            int bytesNeeded = frames * channels * 2;
            if (data.length < bytesNeeded) return;
            try {
                if (playbackLine == null || playbackRate != rate || playbackChannels != channels) {
                    closePlaybackLine();
                    AudioFormat format = new AudioFormat(rate, 16, channels, true, false);
                    SourceDataLine opened = openLineForDevice(format, playbackDevice);
                    opened.open(format, Math.max(bytesNeeded * 8, 4096));
                    opened.start();
                    playbackLine = opened;
                    playbackRate = rate;
                    playbackChannels = channels;
                }
                byte[] out = scalePcm16(data, bytesNeeded, gain);
                playbackLine.write(out, 0, bytesNeeded);
            } catch (Exception ignored) {
            }
        }

        private void closePlaybackLine() {
            SourceDataLine line = playbackLine;
            playbackLine = null;
            if (line != null) {
                try {
                    line.stop();
                    line.close();
                } catch (Exception ignored) {
                }
            }
        }

        private static SourceDataLine openLineForDevice(AudioFormat format, AudioDevice device)
                throws Exception {
            if (device != null && device.getName() != null && !device.getName().isBlank()) {
                String wanted = device.getName().toLowerCase(Locale.ROOT);
                DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
                for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
                    String mixerName = mixerInfo.getName().toLowerCase(Locale.ROOT);
                    if (mixerName.contains(wanted) || wanted.contains(mixerName)) {
                        Mixer mixer = AudioSystem.getMixer(mixerInfo);
                        if (mixer.isLineSupported(info)) {
                            return (SourceDataLine) mixer.getLine(info);
                        }
                    }
                }
            }
            return AudioSystem.getSourceDataLine(format);
        }

        private final SingleFlightStats statsFlight = new SingleFlightStats();

        @Override
        public void turnLimit() {
            synchronized (statsLifecycle) {
                if (closing.get() || sender == null) return;
                var parameters = sender.getParameters();
                for (var encoding : parameters.encodings)
                    encoding.maxBitrate = encoding.maxBitrate == null ? 48000 : Math.min(48000, encoding.maxBitrate);
                sender.setParameters(parameters);
            }
        }

        public CompletableFuture<RTCStatsReport> statsAsync() {
            return statsFlight.request(
                    callback -> {
                        synchronized (statsLifecycle) {
                            if (closing.get()) {
                                callback.accept(null);
                                return;
                            }
                            connection.getStats(callback::accept);
                        }
                    });
        }

        public RTCStatsReport stats(long timeoutMs) {
            try {
                return statsAsync().get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (Exception failure) {
                return null;
            }
        }

        private void set(RTCSessionDescription value, boolean remoteDescription) throws Exception {
            CompletableFuture<Void> result = new CompletableFuture<>();
            pending.add(result);
            SetSessionDescriptionObserver observer =
                    new SetSessionDescriptionObserver() {
                        public void onSuccess() {
                            result.complete(null);
                        }

                        public void onFailure(String ignored) {
                            result.completeExceptionally(
                                    new IllegalStateException("VIDEO_DESCRIPTION_FAILED"));
                        }
                    };
            try {
                if (remoteDescription) connection.setRemoteDescription(value, observer);
                else connection.setLocalDescription(value, observer);
                result.get(10, TimeUnit.SECONDS);
            } finally {
                pending.remove(result);
            }
        }

        @Override
        public void close() {
            if (!closing.compareAndSet(false, true)) return;
            statsFlight.close();
            pending.forEach(
                    future ->
                            future.completeExceptionally(
                                    new IllegalStateException("VIDEO_PEER_CLOSED")));
            gathered.completeExceptionally(new IllegalStateException("VIDEO_PEER_CLOSED"));
            synchronized (trackLifecycle) {
                AudioTrack received = remote;
                if (received != null) received.removeSink(binding);
            }
            closePlaybackLine();

            synchronized (statsLifecycle) {
                if (sending && microphoneInput != null) microphoneInput.stop();
                connection.close();
                if (sender != null) {
                    sender.dispose();
                    sender = null;
                }
            }
            receivers.forEach(RTCRtpReceiver::dispose);
            receivers.clear();
            peers.remove(this);
        }
    }

    static byte[] scalePcm16(byte[] data, int length, double gain) {
        byte[] out = new byte[length];
        if (gain == 1.0) System.arraycopy(data, 0, out, 0, length);
        else if (gain != 0.0) {
            for (int i = 0; i < length; i += 2) {
                short sample = (short) ((data[i] & 0xff) | (data[i + 1] << 8));
                long scaled = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample * gain)));
                out[i] = (byte) scaled;
                out[i + 1] = (byte) (scaled >> 8);
            }
        }
        return out;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        peers.forEach(Peer::close);
        track.dispose();
        source.dispose();
        factory.dispose();
        audio.dispose();
    }
}
