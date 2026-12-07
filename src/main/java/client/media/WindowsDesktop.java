package client.media;

import com.sun.jna.*;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import javafx.geometry.Rectangle2D;
import javafx.stage.Screen;
import java.util.*;

/** Small client-only Win32 bridge: source geometry, process audio, and capture-safe overlays. */
public final class WindowsDesktop {
    private WindowsDesktop() {}
    public static boolean supported() { return com.sun.jna.Platform.isWindows(); }
    private interface User extends StdCallLibrary {
        Pointer FindWindowW(WString type, WString title);
        boolean IsWindow(Pointer window);
        boolean IsIconic(Pointer window);
        int GetWindowThreadProcessId(Pointer window, IntByReference process);
        boolean GetWindowRect(Pointer window, Rect rect);
        boolean EnumDisplayDevicesW(WString device, int index, DisplayDevice out, int flags);
        boolean EnumDisplayMonitors(Pointer dc, Pointer clip, MonitorCallback callback, Pointer data);
        boolean GetMonitorInfoW(Pointer monitor, MonitorInfo out);
        int GetWindowLongW(Pointer window, int index);
        int SetWindowLongW(Pointer window, int index, int value);
        boolean SetWindowDisplayAffinity(Pointer window, int affinity);
        boolean GetWindowDisplayAffinity(Pointer window, IntByReference affinity);
        boolean SetWindowPos(Pointer window, Pointer after, int x, int y, int w, int h, int flags);
        Pointer WindowFromPoint(Point point);
        Pointer GetAncestor(Pointer window, int flags);
    }
    private interface MonitorCallback extends StdCallLibrary.StdCallCallback {
        boolean invoke(Pointer monitor, Pointer dc, Rect rect, Pointer data);
    }
    private interface Dwm extends StdCallLibrary {
        int DwmGetWindowAttribute(Pointer window, int attribute, Rect rect, int size);
    }
    private static final class Api {
        static final User USER = Native.load("user32", User.class);
        static final Dwm DWM = Native.load("dwmapi", Dwm.class);
    }
    @Structure.FieldOrder({"left", "top", "right", "bottom"})
    public static class Rect extends Structure {
        public int left, top, right, bottom;
        Rectangle2D bounds() { return new Rectangle2D(left, top, Math.max(0, right-left), Math.max(0, bottom-top)); }
    }
    @Structure.FieldOrder({"x", "y"})
    public static class Point extends Structure implements Structure.ByValue {
        public int x, y;
    }
    @Structure.FieldOrder({"size", "name", "description", "flags", "id", "key"})
    public static class DisplayDevice extends Structure {
        public int size;
        public char[] name = new char[32], description = new char[128];
        public int flags;
        public char[] id = new char[128], key = new char[128];
        public DisplayDevice() { size = size(); }
    }
    @Structure.FieldOrder({"size", "monitor", "work", "flags", "name"})
    public static class MonitorInfo extends Structure {
        public int size;
        public Rect monitor = new Rect(), work = new Rect();
        public int flags;
        public char[] name = new char[32];
        public MonitorInfo() { size = size(); }
    }
    private record Monitor(Rectangle2D bounds, String name, boolean primary) {}
    private static List<Monitor> monitors() {
        var result = new ArrayList<Monitor>();
        Api.USER.EnumDisplayMonitors(null, null, (handle, dc, rect, data) -> {
            var info = new MonitorInfo();
            if (Api.USER.GetMonitorInfoW(handle, info)) result.add(new Monitor(info.monitor.bounds(), Native.toString(info.name), (info.flags & 1) != 0));
            return true;
        }, null);
        result.sort(Comparator.comparingDouble((Monitor m) -> m.bounds.getMinX()).thenComparingDouble(m -> m.bounds.getMinY()));
        return result;
    }
    public static long processId(long windowId) {
        if (!supported() || windowId == 0) return -1;
        var pid = new IntByReference();
        Pointer window = new Pointer(windowId);
        if (!Api.USER.IsWindow(window) || Api.USER.GetWindowThreadProcessId(window, pid) == 0) return -1;
        return Integer.toUnsignedLong(pid.getValue());
    }
    public static Optional<Rectangle2D> sourceBounds(ScreenVideoInput.Choice source) {
        if (!supported() || source == null) return Optional.empty();
        var monitors = monitors();
        Rectangle2D physical;
        if (source.window()) {
            var hwnd = new Pointer(source.id());
            if (!Api.USER.IsWindow(hwnd) || Api.USER.IsIconic(hwnd)) return Optional.empty();
            var rect = new Rect();
            if (Api.DWM.DwmGetWindowAttribute(hwnd, 9, rect, rect.size()) != 0 && !Api.USER.GetWindowRect(hwnd, rect)) return Optional.empty();
            physical = rect.bounds();
        } else {
            var device = new DisplayDevice();
            if (!Api.USER.EnumDisplayDevicesW(null, Math.toIntExact(source.id()), device, 0)) return Optional.empty();
            String name = Native.toString(device.name);
            physical = monitors.stream().filter(m -> m.name.equals(name)).map(Monitor::bounds).findFirst().orElse(null);
            if (physical == null) return Optional.empty();
        }
        if (physical.getWidth() < 2 || physical.getHeight() < 2) return Optional.empty();
        final Rectangle2D captured = physical;
        var monitor = monitors.stream().max(Comparator.comparingDouble(m -> overlap(m.bounds, captured))).orElse(null);
        if (monitor == null) return Optional.empty();
        var fxScreens = new ArrayList<>(Screen.getScreens());
        fxScreens.sort(Comparator.comparingDouble((Screen s) -> s.getBounds().getMinX()).thenComparingDouble(s -> s.getBounds().getMinY()));
        Screen fx = fxScreens.get(Math.min(monitors.indexOf(monitor), fxScreens.size()-1));
        return Optional.of(toLogical(physical, monitor.bounds, fx.getBounds(), fx.getOutputScaleX(), fx.getOutputScaleY()));
    }
    private static double overlap(Rectangle2D a, Rectangle2D b) {
        return Math.max(0, Math.min(a.getMaxX(), b.getMaxX()) - Math.max(a.getMinX(), b.getMinX()))
                * Math.max(0, Math.min(a.getMaxY(), b.getMaxY()) - Math.max(a.getMinY(), b.getMinY()));
    }
    static Rectangle2D toLogical(Rectangle2D source, Rectangle2D monitor, Rectangle2D logical, double sx, double sy) {
        return new Rectangle2D(logical.getMinX() + (source.getMinX()-monitor.getMinX())/sx,
                logical.getMinY() + (source.getMinY()-monitor.getMinY())/sy, source.getWidth()/sx, source.getHeight()/sy);
    }
    public static long ownWindow(String uniqueTitle) {
        if (!supported()) return 0;
        var handle = Api.USER.FindWindowW(null, new WString(uniqueTitle));
        if (handle == null) return 0;
        long value = Pointer.nativeValue(handle);
        return processId(value) == ProcessHandle.current().pid() ? value : 0;
    }
    public static boolean excludeFromCapture(long handle) {
        if (!supported() || handle == 0) return false;
        var hwnd = new Pointer(handle);
        var affinity = new IntByReference();
        return Api.USER.SetWindowDisplayAffinity(hwnd, 0x11)
                && Api.USER.GetWindowDisplayAffinity(hwnd, affinity) && affinity.getValue() == 0x11;
    }
    public static boolean clickThrough(long handle, boolean enabled) {
        if (!supported() || handle == 0) return false;
        var hwnd = new Pointer(handle);
        int style = Api.USER.GetWindowLongW(hwnd, -20);
        // Drawing must be focusable. Keeping NOACTIVATE set in both modes breaks Glass input.
        style = enabled ? style | 0x20 | 0x08000000 : style & ~(0x20 | 0x08000000);
        Api.USER.SetWindowLongW(hwnd, -20, style | 0x80);
        Api.USER.SetWindowPos(hwnd, null, 0, 0, 0, 0, 0x37);
        int actual = Api.USER.GetWindowLongW(hwnd, -20);
        return ((actual & 0x20) != 0) == enabled && ((actual & 0x08000000) != 0) == enabled;
    }

    /** Read-only native hit test, also used by regression tests for transparent drawing windows. */
    public static long topLevelAt(long referenceWindow, double relativeX, double relativeY) {
        if (!supported() || referenceWindow == 0) return 0;
        var rect = new Rect();
        if (!Api.USER.GetWindowRect(new Pointer(referenceWindow), rect)) return 0;
        var point = new Point(); point.x = (int) (rect.left+(rect.right-rect.left)*relativeX); point.y = (int) (rect.top+(rect.bottom-rect.top)*relativeY);
        var hit = Api.USER.WindowFromPoint(point);
        return hit == null ? 0 : Pointer.nativeValue(Api.USER.GetAncestor(hit, 2));
    }
}
