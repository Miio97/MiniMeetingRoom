// An exclusive OPFS handle makes the file length the committed resume offset.
let access, file;
self.onmessage = async ({ data: { op, key, offset, bytes, length } }) => {
  try {
    let value = null;
    switch (op) {
      case "open": {
        const root = await navigator.storage.getDirectory();
        const dir = await root.getDirectoryHandle("meeting-downloads", {
          create: true,
        });
        file = await dir.getFileHandle(key, { create: true });
        access = await file.createSyncAccessHandle();
        value = access.getSize();
        break;
      }
      case "read": {
        const buffer = new Uint8Array(length);
        if (access.read(buffer, { at: offset }) !== length)
          throw Error("INVALID_PARTIAL");
        self.postMessage({ value: buffer.buffer }, [buffer.buffer]);
        return;
      }
      case "write": {
        if (offset !== access.getSize()) throw Error("INVALID_OFFSET");
        const data = new Uint8Array(bytes);
        let written = 0;
        try {
          while (written < data.length) {
            const n = access.write(data.subarray(written), {
              at: offset + written,
            });
            if (n <= 0) throw Error("DISK_FULL");
            written += n;
          }
          if (access.getSize() >> 20 !== offset >> 20) access.flush();
        } catch (error) {
          access.truncate(offset);
          throw error;
        }
        break;
      }
      case "reset":
        access.truncate(0);
        access.flush();
        break;
      case "save":
        access.flush();
        access.close();
        access = null;
        value = await file.getFile();
        break;
      default:
        throw Error("INVALID_OPERATION");
    }
    self.postMessage({ value });
  } catch (error) {
    self.postMessage({ error: error.message });
  }
};
