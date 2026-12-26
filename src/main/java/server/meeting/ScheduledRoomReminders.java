package server.meeting;

import server.auth.JakartaOtpMailSender;
import server.auth.OtpMailSender.MailDeliveryException;

import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class ScheduledRoomReminders implements AutoCloseable {
    private static final DateTimeFormatter VIETNAM_TIME =
            DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy").withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private final ScheduledExecutorService worker =
            Executors.newSingleThreadScheduledExecutor(
                    Thread.ofPlatform().daemon().name("meeting-reminder").factory());
    private final JakartaOtpMailSender mail = new JakartaOtpMailSender();

    ScheduledRoomReminders(RoomRepository repository, String instance, Clock clock,
            server.auth.Inbox inbox, Function<RoomRepository.Reminder, String> pinForEmail) {
        worker.scheduleWithFixedDelay(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    RoomRepository.Reminder reminder = repository.claimReminder(instance, clock.instant());
                    if (reminder == null) return;
                    try {
                        if (!repository.currentReminder(reminder)) continue;
                        inbox.notify(reminder.owner(), "REMINDER", "Sắp đến giờ họp “" + reminder.title()
                                + "” lúc " + VIETNAM_TIME.format(reminder.start()) + " · " + reminder.code(),
                                reminder.eventKey());
                        String email = repository.reminderEmail(reminder.owner());
                        if (!clock.instant().isBefore(reminder.start())
                                || Thread.currentThread().isInterrupted() || !repository.currentReminder(reminder)) continue;
                        mail.deliver(email, "Mini Meeting Room - Nhắc lịch họp",
                                "Cuộc họp: " + reminder.title()
                                        + "\nGiờ bắt đầu: " + VIETNAM_TIME.format(reminder.start())
                                        + " (giờ Việt Nam)"
                                        + "\nMã phòng: " + reminder.code()
                                        + pinForEmail.apply(reminder)
                                        + "\n\nĐăng nhập Mini Meeting Room và chọn Lịch hẹn để mở phòng.");
                        repository.completeReminder(reminder, clock.instant());
                    } catch (MailDeliveryException | RoomException failure) {
                        System.err.println("MEETING_REMINDER_DELIVERY_RETRY");
                    }
                }
            } catch (SQLException failure) {
                System.err.println("MEETING_REMINDER_DATABASE_UNAVAILABLE");
            }
        }, 0, 2, TimeUnit.SECONDS);
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }
}
