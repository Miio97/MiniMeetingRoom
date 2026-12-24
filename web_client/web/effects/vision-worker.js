// The WASM loader installs ModuleFactory via importScripts in a classic worker.
const vision = import('./models/vision_bundle.mjs');

let wasm, pose, gestures, masking, face;
const model = name => ({modelAssetPath: new URL('models/' + name + '.task', self.location).href});

// The same independent gesture rules are used by FaceGestures on Desktop.
let closedSince, mouthSince, last, until, motion, turnAt, downAt, turn = 0;
function expressions(scores, l, r, nose, aspect, now) {
  const labels = [];
  if (!scores || now - last > 350) {
    closedSince = mouthSince = downAt = until = undefined;
    turn = 0;
  }
  last = now;
  if (!scores) return labels;
  const left = scores.eyeBlinkLeft, right = scores.eyeBlinkRight;
  if (left > .67 && right < .28) labels.push('Face_WinkLeft');
  if (right > .67 && left < .28) labels.push('Face_WinkRight');
  if (left > .65 && right > .65) {
    closedSince ??= now;
    if (now - closedSince >= 175) labels.push('Face_Closed');
  } else closedSince = undefined;
  if (scores.jawOpen > .62) {
    mouthSince ??= now;
    if (now - mouthSince >= 110) labels.push('Face_Open');
  } else mouthSince = undefined;
  if (scores.mouthPucker > .68) labels.push('Face_Pucker');
  if (scores.browInnerUp > .62) labels.push('Face_Raise');
  if (Math.min(scores.browDownLeft, scores.browDownRight) > .46) labels.push('Face_Frown');
  const a = scores.mouthSmileLeft, b = scores.mouthSmileRight;
  if (Math.min(a,b) > .62) labels.push('Face_Smile');
  if (Math.max(a,b) > .6 && Math.abs(a-b) > .43) labels.push('Face_Smirk');
  const dx = r.x - l.x, dy = (r.y - l.y) * aspect;
  const square = dx * dx + dy * dy, angle = Math.atan2(dy,dx);
  if (square < .0004) return labels;
  if (angle > .32) labels.push('Face_TiltLeft');
  if (angle < -.32) labels.push('Face_TiltRight');
  const x = nose.x - (l.x + r.x) / 2, y = (nose.y - (l.y + r.y) / 2) * aspect;
  const yaw = (x * dx + y * dy) / square, pitch = (y * dx - x * dy) / square;
  if (pitch > .79) downAt = now;
  if (pitch < .57 && now - downAt < 650) {
    motion = 'Face_Nod';
    until = now + 360;
    downAt = undefined;
  }
  if (Math.abs(yaw) > .27) {
    if (turn * yaw < 0 && now - turnAt < 750) {
      motion = 'Face_Shake';
      until = now + 360;
    }
    turn = yaw;
    turnAt = now;
  }
  if (now < until) labels.unshift(motion);
  return labels;
}

self.onmessage = async ({data: {image, hands, facial, background, timestamp, assistant}}) => {
  try {
    const {FilesetResolver, GestureRecognizer, PoseLandmarker, FaceLandmarker} = await vision;
    const runningMode = timestamp == null ? 'IMAGE' : 'VIDEO';
    wasm ??= await FilesetResolver.forVisionTasks(new URL('models/wasm', self.location).href);
    if (assistant) {
      let present = false, palm = false;
      if (facial) {
        face ??= await FaceLandmarker.createFromOptions(wasm, {
          baseOptions: model('face_landmarker'), numFaces: 1, runningMode
        });
        present = face.detect(image).faceLandmarks.length > 0;
      }
      if (hands) {
        gestures ??= await GestureRecognizer.createFromOptions(wasm, {
          baseOptions: model('gesture_recognizer'), numHands: 2, runningMode
        });
        palm = gestures.recognize(image).gestures.some(([g]) => g?.categoryName === 'Open_Palm' && g.score >= .65);
      }
      self.postMessage({present, palm});
      return;
    }
    if (facial) {
      face ??= await FaceLandmarker.createFromOptions(wasm, {
        baseOptions:model('face_landmarker'), numFaces:1, runningMode, outputFaceBlendshapes:true
      });
      const result = timestamp == null ? face.detect(image) : face.detectForVideo(image, timestamp);
      const p = result.faceLandmarks[0];
      if (!p) {
        expressions(null, null, null, null, 0, timestamp);
        self.postMessage({labels:[]});
        return;
      }
      const mid = (a,b) => ({x:(p[a].x+p[b].x)/2, y:(p[a].y+p[b].y)/2, visibility:1});
      const left = mid(33,133), right = mid(362,263);
      const scores = Object.fromEntries(result.faceBlendshapes[0].categories.map(c => [c.categoryName,c.score]));
      const labels = expressions(scores, left, right, p[1], image.height / image.width, timestamp);
      self.postMessage({labels, face:{left, right, nose:p[1], lips:mid(13,14), brow:scores.browInnerUp}});
      return;
    }
    if (hands) {
      gestures ??= await GestureRecognizer.createFromOptions(wasm, {
        baseOptions: model('gesture_recognizer'), numHands: 2, runningMode
      });
      const detected = timestamp == null ? gestures.recognize(image) : gestures.recognizeForVideo(image, timestamp);
      const labels = detected.gestures.map(group => group[0]).filter(g => g && g.score >= .6)
        .map(g => g.categoryName);
      self.postMessage({labels, hands:detected.landmarks});
      return;
    }
    if (!pose || background !== masking) {
      pose?.close();
      pose = await PoseLandmarker.createFromOptions(wasm, {
        baseOptions: model('pose_landmarker_lite'), runningMode, outputSegmentationMasks: background,
        minPoseDetectionConfidence: .45, minPosePresenceConfidence: .45
      });
      masking = background;
    }
    const {width, height} = image;
    const result = timestamp == null ? pose.detect(image) : pose.detectForVideo(image, timestamp);
    try {
      const points = result.landmarks[0];
      const mask = result.segmentationMasks?.[0]?.getAsFloat32Array().slice();
      self.postMessage({points, mask, width, height}, mask ? [mask.buffer] : []);
    } finally {
      result.close();
    }
  } catch (error) {
    self.postMessage({error: String(error)});
  } finally {
    image.close();
  }
};
