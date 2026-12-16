package client.media;

import dev.onvoid.webrtc.*;
import dev.onvoid.webrtc.media.*;
import dev.onvoid.webrtc.media.audio.*;
import dev.onvoid.webrtc.media.video.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Video-only native owner; dummy ADM never opens microphone or speaker devices. */
public final class NativeVideoSession implements AutoCloseable {
    private final AudioDeviceModule audio = new AudioDeviceModule(AudioLayer.kDummyAudio);
    private final PeerConnectionFactory factory;
    private final CustomVideoSource anchorSource;
    private final VideoTrack anchor;
    private final Set<Peer> peers = ConcurrentHashMap.newKeySet();
    private VideoCallController.Signaling signaling;

    NativeVideoSession ice(VideoCallController.Signaling signaling) {
        this.signaling = signaling;
        return this;
    }

    private final AtomicBoolean closed = new AtomicBoolean();

    public NativeVideoSession() {
        PeerConnectionFactory created = null;
        CustomVideoSource source = null;
        VideoTrack track = null;
        try {
            created = new PeerConnectionFactory(audio);
            source = new CustomVideoSource();
            track = created.createVideoTrack("receive-anchor", source);
        } catch (RuntimeException | Error failure) {
            if (track != null) track.dispose();
            if (source != null) source.dispose();
            if (created != null) created.dispose();
            audio.dispose();
            throw failure;
        }
        factory = created;
        anchorSource = source;
        anchor = track;
    }

    public VideoInput withEffects(VideoInput input, client.effects.CameraEffects effects,
                                  java.util.function.BooleanSupplier permission) {
        return new EffectsInput(factory, input, effects, permission);
    }

    public Peer publisher(VideoInput input, VideoFrameMailbox preview) {
        return publisher(input, preview, 2500000, Math.min(30, input.fps()));
    }

    public Peer publisher(VideoInput input, VideoFrameMailbox preview, int bitrate, int fps) {
        return publisher(input, preview, bitrate, fps, true);
    }

    public Peer publisher(VideoInput input, VideoFrameMailbox preview, int bitrate, int fps, boolean simulcast) {
        VideoTrack track = factory.createVideoTrack("camera-video", input.source());
        try {
            Peer peer;
            try { peer = new Peer(track, true, preview, bitrate, fps, simulcast, input); }
            catch (RuntimeException unsupported) {
                peer = new Peer(track, true, preview, bitrate, fps, false, input);
            }
            peer.screen = input instanceof ScreenVideoInput;
            peer.sourceWidth = input.width();
            peer.sourceHeight = input.height();
            peer.sourceFps = input.fps();
            return peer;
        } catch (RuntimeException | LinkageError failure) {
            track.dispose();
            throw failure;
        }
    }

    public Peer subscriber(VideoFrameMailbox output) {
        return new Peer(anchor, false, output, 700000, 15);
    }

    /** Local capture track without a PeerConnection; pre-join never publishes camera. */
    public Preview preview(VideoInput input, VideoFrameMailbox output) {
        return new Preview(input, output);
    }

    public final class Preview implements AutoCloseable {
        private final VideoTrack track;
        private final VideoFrameMailbox output;
        private final VideoTrackSink binding;
        private final AtomicBoolean closing = new AtomicBoolean();

        private Preview(VideoInput input, VideoFrameMailbox output) {
            if (closed.get()) throw new IllegalStateException("VIDEO_OWNER_CLOSED");
            this.output = output;
            binding = output.bind();
            track = factory.createVideoTrack("camera-preview", input.source());
            try {
                track.addSink(binding);
            } catch (RuntimeException failure) {
                track.dispose();
                throw failure;
            }
        }

        @Override
        public void close() {
            if (closing.compareAndSet(false, true)) {
                track.removeSink(binding);
                output.pause();
                track.dispose();
            }
        }
    }

    public final class Peer implements PeerConnectionObserver, AutoCloseable, DirectMedia.Peer {
        private final RTCPeerConnection connection;
        private final boolean publisher;
        private VideoTrack local;
        private final VideoFrameMailbox sink;
        private VideoTrackSink binding;
        private final AtomicBoolean closing = new AtomicBoolean();
        private final CompletableFuture<Void> gathered = new CompletableFuture<>();
        private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
        private final List<RTCRtpReceiver> receivers = new CopyOnWriteArrayList<>();
        private final Object trackLifecycle = new Object();
        private final Object nativeLifecycle = new Object();
        private RTCRtpSender sender;
        private int sourceWidth, sourceHeight, sourceFps = 30;
        private final SingleFlightStats statsFlight = new SingleFlightStats();
        private volatile VideoTrack remote;
        private volatile RTCPeerConnectionState state = RTCPeerConnectionState.NEW;
        private volatile boolean presentationPaused;
        private volatile VideoTrackSink outputBinding;

        private VideoTrackSink bindOutput() {
            outputBinding = sink.bind();
            return frame -> {
                if (presentationPaused) frame.release();
                else outputBinding.onVideoFrame(frame);
            };
        }

        public void pausePresentation(boolean paused) {
            if (presentationPaused == paused) return;
            if (paused) {
                presentationPaused = true;
                sink.pause(); // Invalidates conversions already running when PAUSE arrived.
            } else {
                outputBinding = sink.bind();
                presentationPaused = false;
            }
        }

        public boolean presentationPaused() {
            return presentationPaused;
        }

        private Peer(
                VideoTrack track, boolean publisher, VideoFrameMailbox sink, int bitrate, int fps) {
            this(track, publisher, sink, bitrate, fps, false, null);
        }

        private Peer(
                VideoTrack track, boolean publisher, VideoFrameMailbox sink, int bitrate, int fps, boolean multilayer, VideoInput input) {
            if (closed.get()) throw new IllegalStateException("VIDEO_OWNER_CLOSED");
            this.publisher = publisher;
            this.local = track;
            this.sink = sink;
            this.binding = bindOutput();
            connection = factory.createPeerConnection(DirectMedia.configuration(signaling), this);
            if (connection == null) throw new IllegalStateException("VIDEO_PEER_FAILED");
            try {
                RTCRtpTransceiverInit init = new RTCRtpTransceiverInit();
                init.direction =
                        publisher
                                ? RTCRtpTransceiverDirection.SEND_ONLY
                                : RTCRtpTransceiverDirection.RECV_ONLY;
                if (publisher) {
                    var encodings = new ArrayList<RTCRtpEncodingParameters>();
                    String[] rids = {"low", "mid", "high"};
                    for (int i = multilayer ? 0 : 2; i < 3; i++) {
                        var encoding = new RTCRtpEncodingParameters();
                        if (multilayer) encoding.rid = rids[i];
                        encoding.active = !multilayer || i == 0;
                        encoding.maxBitrate = i == 0 ? 200000 : i == 1 ? 600000 : bitrate;
                        encoding.maxFramerate = (double) fps;
                        encoding.scaleResolutionDownBy = (double) (1 << (2 - i));
                        if (!(input instanceof ScreenVideoInput)) {
                            encoding.maxBitrate = Math.min(encoding.maxBitrate, client.UI.admin.ApplicationProfile.kbps * 1000);
                            encoding.maxFramerate = Math.min(encoding.maxFramerate, client.UI.admin.ApplicationProfile.fps);
                            encoding.scaleResolutionDownBy = Math.max(encoding.scaleResolutionDownBy,
                                    (double) input.height() / client.UI.admin.ApplicationProfile.height);
                        }
                        encodings.add(encoding);
                    }
                    init.sendEncodings = encodings;
                }
                RTCRtpTransceiver transceiver = connection.addTransceiver(track, init);
                try {
                    if (publisher) sender = transceiver.getSender();
                    transceiver.setCodecPreferences(
                            factory.getRtpSenderCapabilities(MediaType.VIDEO).getCodecs().stream()
                                    .filter(codec -> "VP8".equalsIgnoreCase(codec.getName()))
                                    .toList());
                } finally {
                    transceiver.dispose();
                }
                if (publisher) track.addSink(binding);
                peers.add(this);
            } catch (RuntimeException | LinkageError failure) {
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

        /**
         * Detach before the owner disposes the input. The transport survives, the device does not.
         */
        public void pauseInput() {
            synchronized (nativeLifecycle) {
                if (!publisher || closing.get() || local == null) return;
                sender.replaceTrack(null);
                local.removeSink(binding);
                local.dispose();
                local = null;
                sink.pause();
            }
        }

        /**
         * Same media kind and negotiated codec; SDK rejects unsupported replacement instead of
         * renegotiating.
         */
        public void resumeInput(VideoInput input) {
            synchronized (nativeLifecycle) {
                if (!publisher || closing.get() || local != null)
                    throw new IllegalStateException("VIDEO_REUSE_UNAVAILABLE");
                VideoTrack next = factory.createVideoTrack("camera-video", input.source());
                VideoTrackSink nextBinding = bindOutput();
                try {
                    sender.replaceTrack(next);
                    next.addSink(nextBinding);
                } catch (RuntimeException | Error failure) {
                    next.dispose();
                    throw failure;
                }
                local = next;
                binding = nextBinding;
                sourceWidth = input.width();
                sourceHeight = input.height();
                sourceFps = input.fps();
            }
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
                    if (receiver.getTrack() instanceof VideoTrack video && remote == null) {
                        remote = video;
                        video.addSink(binding);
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
        }

        private boolean transmissionPaused;
        private boolean screen;
        private AdaptiveVideoPolicy.Profile ceiling = AdaptiveVideoPolicy.Profile.HD;

        private boolean turn;

        @Override
        public void turnLimit() {
            synchronized (nativeLifecycle) {
                if (screen || turn || closing.get()) return;
                turn = true;
                quality(budget, budgetReason, budgetConfig);
            }
        }

        public void cameraCeiling(AdaptiveVideoPolicy.Profile next) {
            synchronized (nativeLifecycle) {
                if (ceiling == next) return;
                ceiling = next;
                quality(budget, budgetReason, budgetConfig);
            }
        }
        private Set<String> demanded = Set.of("low");
        private AdaptiveVideoPolicy.Profile budget = AdaptiveVideoPolicy.Profile.HD;
        private NetworkSample.Limitation budgetReason = NetworkSample.Limitation.UNKNOWN;
        private NetworkStatsConfig budgetConfig = NetworkStatsConfig.defaults();

        public void layers(Set<String> layers) {
            synchronized (nativeLifecycle) {
                demanded = Set.copyOf(layers);
                quality(budget, budgetReason, budgetConfig);
            }
        }

        public boolean simulcast() {
            synchronized (nativeLifecycle) {
                return sender != null && sender.getParameters().encodings.size() == 3;
            }
        }

        public void quality(AdaptiveVideoPolicy.Profile profile) {
            quality(profile, NetworkSample.Limitation.UNKNOWN, NetworkStatsConfig.defaults());
        }

        public void quality(
                AdaptiveVideoPolicy.Profile profile,
                NetworkSample.Limitation reason,
                NetworkStatsConfig config) {
            synchronized (nativeLifecycle) {
                if (closing.get() || sender == null) return;
                RTCRtpSendParameters parameters = sender.getParameters();
                if (parameters.encodings == null || parameters.encodings.isEmpty())
                    throw new IllegalStateException("VIDEO_ENCODINGS_UNAVAILABLE");
                parameters.degradationPreference = RTCDegradationPreference.MAINTAIN_RESOLUTION;
                budget = profile;
                budgetReason = reason;
                budgetConfig = config;
                if (profile != AdaptiveVideoPolicy.Profile.VOICE_PRIORITY && profile.ordinal() > ceiling.ordinal())
                    profile = ceiling;
                // Native VP8 requires a common frame-rate ceiling across simulcast layers.
                int fpsLimit = parameters.encodings.size() == 1 || demanded.contains("high")
                        ? sourceFps : Math.min(sourceFps, demanded.contains("mid") ? 24 : 15);
                for (var encoding : parameters.encodings) {
                    int index = encoding.rid == null ? -1 : List.of("low", "mid", "high").indexOf(encoding.rid);
                    var target = index < 0 ? profile : AdaptiveVideoPolicy.Profile.values()[Math.min(index, Math.min(2, profile.ordinal()))];
                    encoding.active = !transmissionPaused && profile != AdaptiveVideoPolicy.Profile.VOICE_PRIORITY
                            && (index < 0 || demanded.contains(encoding.rid));
                    encoding.maxBitrate =
                            switch (target) {
                                case HD -> config.hdBitrate();
                                case LOW -> config.lowBitrate();
                                default -> config.savingBitrate();
                            };
                    encoding.maxFramerate =
                            (double)
                                    Math.min(
                                            fpsLimit,
                                            reason == NetworkSample.Limitation.CPU_LIMITED
                                                    ? 15
                                                    : profile.fps);
                    if (screen && target == AdaptiveVideoPolicy.Profile.HD) {
                        encoding.maxBitrate = ScreenVideoInput.Settings.configured().bitrate();
                        encoding.scaleResolutionDownBy = 1.0;
                    } else {
                        // Keep distinct spatial layers even when the input is smaller than 720p.
                        double base = index < 0 ? 1 : 1 << (2 - index);
                        encoding.scaleResolutionDownBy = Math.max(base, Math.max(
                                (double) sourceWidth / target.width, (double) sourceHeight / target.height));
                        if (!screen) {
                            if (turn) {
                                encoding.maxBitrate = Math.min(encoding.maxBitrate, 1500000);
                                encoding.maxFramerate = Math.min(encoding.maxFramerate, 24);
                                encoding.scaleResolutionDownBy = Math.max(encoding.scaleResolutionDownBy,
                                        Math.max(sourceWidth / 1280.0, sourceHeight / 720.0));
                            }
                            encoding.maxBitrate = Math.min(encoding.maxBitrate, client.UI.admin.ApplicationProfile.kbps * 1000);
                            encoding.maxFramerate = Math.min(encoding.maxFramerate, client.UI.admin.ApplicationProfile.fps);
                            encoding.scaleResolutionDownBy = Math.max(encoding.scaleResolutionDownBy,
                                    (double) sourceHeight / client.UI.admin.ApplicationProfile.height);
                        }
                    }
                }
                sender.setParameters(parameters);
                if (profile != AdaptiveVideoPolicy.Profile.VOICE_PRIORITY)
                    sender.generateKeyFrame();
            }
        }

        /** Preserve a screen publication's own bitrate/size settings during voice-only fallback. */
        public void pauseTransmission(boolean pause) {
            synchronized (nativeLifecycle) {
                if (closing.get() || sender == null) return;
                var parameters = sender.getParameters();
                transmissionPaused = pause;
                for (var encoding : parameters.encodings) encoding.active = !pause && budget != AdaptiveVideoPolicy.Profile.VOICE_PRIORITY && (encoding.rid == null || encoding.rid.isEmpty() || demanded.contains(encoding.rid));
                sender.setParameters(parameters);
                if (!pause) sender.generateKeyFrame();
            }
        }

        public CompletableFuture<RTCStatsReport> statsAsync() {
            return statsFlight.request(
                    callback -> {
                        synchronized (nativeLifecycle) {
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
            } catch (Error failure) {
                // The JNI SDP parser can throw a plain java.lang.Error before invoking
                // its observer. Normalize that operation failure without swallowing VM errors.
                if (failure.getClass() != Error.class) throw failure;
                throw new IllegalStateException("VIDEO_DESCRIPTION_FAILED", failure);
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
                if (publisher && local != null) local.removeSink(binding);
                VideoTrack received = remote;
                if (received != null) received.removeSink(binding);
            }
            sink.pause();
            synchronized (nativeLifecycle) {
                connection.close();
                if (sender != null) {
                    sender.dispose();
                    sender = null;
                }
            }
            receivers.forEach(RTCRtpReceiver::dispose);
            receivers.clear();
            if (publisher && local != null) {
                local.dispose();
                local = null;
            }
            peers.remove(this);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        peers.forEach(Peer::close);
        anchor.dispose();
        anchorSource.dispose();
        factory.dispose();
        audio.dispose();
    }
}
