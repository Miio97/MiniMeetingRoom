package main

import (
	"github.com/pion/rtp"
	"net/http/httptest"
	"reflect"
	"testing"
	"time"
)

func TestRoomViewportLimits(t *testing.T) {
	for _, tc := range []struct {
		kind string
		grid bool
		want int
	}{
		{"VIDEO", false, 6},
		{"VIDEO", true, 12},
		{"AUDIO", false, 50},
		{"AUDIO", true, 50},
	} {
		req := controlRequest{Kind: tc.kind, Grid: tc.grid}
		if got := req.viewportLimit(); got != tc.want {
			t.Errorf("kind=%s grid=%t: got %d, want %d", tc.kind, tc.grid, got, tc.want)
		}
	}
}

func TestDemandFollowsLiveSubscriptions(t *testing.T) {
	source := &mediaPeer{id: "pub", room: "r", owner: "sender", publisher: true, simulcast: true}
	low := &mediaPeer{id: "a", room: "r", owner: "a", generation: 1, upstream: source, layer: "low", queue: newPacketQueue()}
	high := &mediaPeer{id: "b", room: "r", owner: "b", generation: 1, upstream: source, layer: "high", queue: newPacketQueue()}
	e := &engine{peers: map[string]*mediaPeer{"pub": source, "a": low, "b": high}, leases: map[string]mediaLease{
		"a": {room: "r", generation: 1, expiry: time.Now().Add(time.Minute)},
		"b": {room: "r", generation: 1, expiry: time.Now().Add(time.Minute)},
	}}
	if got := e.layerDemandLocked(source); !reflect.DeepEqual(got, []string{"low", "high"}) {
		t.Fatal(got)
	}
	response := httptest.NewRecorder()
	e.changeLayer(response, controlRequest{Transport: "b", Room: "r", Participant: "b", Generation: 1, Layer: "mid"})
	if response.Code != 200 {
		t.Fatal(response.Code)
	}
	if got := e.layerDemandLocked(source); !reflect.DeepEqual(got, []string{"low", "mid"}) {
		t.Fatal(got)
	}
	high.closed.Store(true)
	delete(e.peers, "a")
	if len(e.layerDemandLocked(source)) != 0 {
		t.Fatal("unused encodings must stop")
	}
	forbidden := httptest.NewRecorder()
	e.changeLayer(forbidden, controlRequest{Transport: "b", Room: "r", Participant: "a", Generation: 1, Layer: "high"})
	if forbidden.Code != 403 {
		t.Fatal("layer ownership was not enforced")
	}
}
func TestVp8KeyframeGate(t *testing.T) {
	if !vp8Keyframe([]byte{0x10, 0x00, 0, 0}) {
		t.Fatal("keyframe not detected")
	}
	if vp8Keyframe([]byte{0x10, 0x01, 0, 0}) || vp8Keyframe([]byte{0, 0, 0}) || vp8Keyframe(nil) {
		t.Fatal("unsafe stream switch")
	}
}

func TestSwitchPreservesLossReorderingAndRewritesVp8(t *testing.T) {
	var switching simulcastSwitch
	packet := func(ssrc uint32, seq uint16, ts uint32, key bool) *rtp.Packet {
		frame := byte(1)
		if key {
			frame = 0
		}
		return &rtp.Packet{Header: rtp.Header{SSRC: ssrc, SequenceNumber: seq, Timestamp: ts},
			Payload: []byte{0x90, 0x80, 0x81, 0x23, frame, 42}}
	}
	first := packet(1, 100, 10000, true)
	if !switching.translate(first) || len(first.Payload) != 3 || first.Payload[0] != 0x10 {
		t.Fatal("invalid VP8 translation")
	}
	gap := packet(1, 103, 13000, false)
	if !switching.translate(gap) || gap.SequenceNumber != 103 {
		t.Fatal("upstream packet loss was hidden")
	}
	reordered := packet(1, 102, 13000, false)
	if !switching.translate(reordered) || reordered.SequenceNumber != 102 {
		t.Fatal("reordered packet corrupted counters")
	}
	if switching.translate(packet(2, 500, 900000, false)) {
		t.Fatal("switched without keyframe")
	}
	next := packet(2, 501, 900000, true)
	if !switching.translate(next) || next.SequenceNumber != 104 || next.Timestamp != 16000 {
		t.Fatalf("discontinuity: %+v", next.Header)
	}
	after := packet(2, 503, 903000, false)
	if !switching.translate(after) || after.SequenceNumber != 106 || after.Timestamp != 19000 {
		t.Fatal("loss gap was not retained after switching")
	}
}
