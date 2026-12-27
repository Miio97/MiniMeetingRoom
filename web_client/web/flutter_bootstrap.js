{{flutter_js}}
{{flutter_build_config}}

// Fetch CanvasKit and Dart now. The app needs the deferred JS bridges before main().
const bridgesReady = new Promise(resolve =>
  document.addEventListener('DOMContentLoaded', resolve, {once: true}));
function startupError() {
  const message = document.getElementById('startup-message');
  if (message) message.textContent = 'Không tải được ứng dụng. Vui lòng tải lại trang.';
}
_flutter.loader.load({
  onEntrypointLoaded: async initializer => {
    try {
      const engine = await initializer.initializeEngine();
      await bridgesReady;
      await engine.runApp();
    } catch (_) { startupError(); }
  }
}).catch(startupError);
