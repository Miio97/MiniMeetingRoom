package server.filetransfer;

import java.io.IOException;
import java.sql.SQLException;

/** Cleans attachments from older rooms without opening a file transport listener. */
public final class LegacyFileCleanup implements AutoCloseable {
    private final FileStorageService storage;
    private final FileRetentionService retention;
    private final FileMetadataRepository repository;
    private final FileTransferService service;

    public LegacyFileCleanup(TransferConfig config, String instance) throws IOException {
        if (!config.enabled()) {
            storage = null;
            retention = null;
            repository = null;
            service = null;
            return;
        }
        repository = new FileMetadataRepository();
        repository.legacyOwner(instance);
        storage = new FileStorageService(
                config.storagePath(), config.quotaBytes(), config.maxFileBytes(),
                config.maxPendingPerUser(), config.expiry(), config.resumeEnabled());
        retention = new FileRetentionService(repository, storage);
        service = new FileTransferService(repository, storage, config);
    }

    public FileTransferService service() { return service; }
    public FileMetadataRepository repository() { return repository; }
    public TransferStorage storage() { return storage; }

    public void clean(long roomId) throws SQLException, IOException {
        if (retention != null) retention.sweepRoom(roomId);
    }

    public boolean pending(long roomId) throws IOException {
        return retention != null && retention.pending(roomId);
    }

    @Override
    public void close() {
        if (storage != null) service.closeStorageWhenIdle(storage::close);
    }
}
