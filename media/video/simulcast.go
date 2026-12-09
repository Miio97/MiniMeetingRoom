package main

import (
	"github.com/pion/rtp"
	"github.com/pion/rtp/codecs"
	"net/http"
)

func validLayer(layer string) bool { return layer == "low" || layer == "mid" || layer == "high" }

func vp8Keyframe(data []byte) bool {
	var vp8 codecs.VP8Packet
	payload, err := vp8.Unmarshal(data)
	return err == nil && vp8.S == 1 && vp8.PID == 0 && len(payload) > 0 && payload[0]&1 == 0
}

func (e *engine) changeLayer(w http.ResponseWriter, request controlRequest) {
	e.mu.Lock()
	peer := e.peers[request.Transport]
	if !validLayer(request.Layer) || peer == nil || peer.publisher || peer.owner != request.Participant ||
		peer.room != request.Room || peer.generation != request.Generation || !e.liveLocked(peer.owner, peer.room, peer.generation) {
		e.mu.Unlock()
		reply(w, 403, map[string]any{"code": "MEDIA_CLOSED"})
		return
	}
	source := peer.upstream
	if source != nil && source.simulcast && peer.layer != request.Layer {
		peer.layer = request.Layer
		e.sourcesChangedLocked()
	}
	e.mu.Unlock()
	e.keyframe(source)
	reply(w, 200, map[string]any{"ok": true})
}

// A publisher receives only the layers its current room subscribers request.
func (e *engine) layerDemandLocked(source *mediaPeer) []string {
	wanted := map[string]bool{}
	for _, peer := range e.peers {
		if !peer.publisher && peer.upstream == source && !peer.closed.Load() && e.liveLocked(peer.owner, peer.room, peer.generation) {
			wanted[peer.layer] = true
			if validLayer(peer.forwardLayer) {
				wanted[peer.forwardLayer] = true
			}
		}
	}
	result := []string{}
	for _, layer := range []string{"low", "mid", "high"} {
		if wanted[layer] {
			result = append(result, layer)
		}
	}
	return result
}

// RID streams have independent RTP counters and VP8 picture IDs. Present one
// continuous stream, while preserving missing packet numbers for NACK recovery.
type simulcastSwitch struct {
	started                                   bool
	ssrc                                      uint32
	sequenceOffset, lastSequence              uint16
	timestampOffset, lastTimestamp, frameStep uint32
}

func (s *simulcastSwitch) translate(packet *rtp.Packet) bool {
	var descriptor codecs.VP8Packet
	frame, err := descriptor.Unmarshal(packet.Payload)
	if err != nil || len(frame) == 0 {
		return false
	}
	changed := !s.started || s.ssrc != packet.SSRC
	if changed && !(descriptor.S == 1 && descriptor.PID == 0 && frame[0]&1 == 0) {
		return false
	}
	if changed {
		if s.started {
			s.sequenceOffset = s.lastSequence + 1 - packet.SequenceNumber
			step := s.frameStep
			if step == 0 {
				step = 3000
			}
			s.timestampOffset = s.lastTimestamp + step - packet.Timestamp
		}
		s.ssrc = packet.SSRC
	}
	sequence := packet.SequenceNumber + s.sequenceOffset
	timestamp := packet.Timestamp + s.timestampOffset
	if !s.started || int16(sequence-s.lastSequence) > 0 {
		s.lastSequence = sequence
	}
	if s.started && int32(timestamp-s.lastTimestamp) > 0 {
		delta := timestamp - s.lastTimestamp
		if !changed && delta < 90000 {
			s.frameStep = delta
		}
		s.lastTimestamp = timestamp
	} else if !s.started {
		s.lastTimestamp = timestamp
	}
	s.started = true
	packet.SequenceNumber, packet.Timestamp = sequence, timestamp
	// Optional VP8 I/L/T/K fields are local to each encoder. They are unnecessary
	// when every temporal packet is forwarded, and must not jump across RIDs.
	header := packet.Payload[0] & 0x3f
	packet.Payload = packet.Payload[len(packet.Payload)-len(frame)-1:]
	packet.Payload[0] = header
	return true
}
