package client.UI.screens;

import client.UI.components.ToastLayer;

import client.UI.SceneManager;
import client.UI.ThemeManager;
import client.UI.components.*;

import common.auth.AuthResponse;
import common.auth.AuthValidation;

import javafx.animation.KeyValue;
import javafx.animation.Interpolator;
import javafx.beans.property.SimpleDoubleProperty;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.shape.SVGPath;
import javafx.animation.PauseTransition;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Existing JavaFX authentication form, including email verification and password recovery. */
public final class AuthScreen extends StackPane {
    private enum Step {
        LOGIN,
        REGISTER,
        REGISTER_OTP,
        RESET_EMAIL,
        RESET_PASSWORD
    }

    private final SceneManager manager;
    private final VBox form = new VBox(10);
    private final List<Input> inputs = new ArrayList<>();
    private final SimpleDoubleProperty slide = new SimpleDoubleProperty();
    private final Timeline transition = new Timeline();
    private boolean sweeping, towardSignup;
    private Step step = Step.LOGIN;
    private boolean pending, disposed;
    private long generation, resendAfter;
    private String submitText = "",
            pendingEmail = "",
            pendingUsername = "",
            pendingRegistrationChallenge = "";
    private Button submitButton, resendButton;
    private Timeline cooldown;
    private final ScrollPane scroll = Ui.scroll(null);
    private final PauseTransition welcome = new PauseTransition(Duration.millis(450));

    public AuthScreen(SceneManager manager) {
        getStyleClass().add("auth-screen");
        getStylesheets().add(getClass().getResource("/styles/auth.css").toExternalForm());
        this.manager = manager;
        String savedTheme = Workspace.saved("light", "");
        if (!savedTheme.isBlank()) ThemeManager.setLight(Boolean.parseBoolean(savedTheme));
        var theme = ThemeManager.toggleButton();
        theme.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        Runnable themeIcon = () -> theme.setGraphic(symbol(ThemeManager.isLight()
                ? "M21 14A9.5 9.5 0 0 1 10 3A9.5 9.5 0 1 0 21 14Z"
                : "M17 12A5 5 0 1 1 7 12A5 5 0 1 1 17 12 M12 1v3M12 20v3M1 12h3M20 12h3M4 4l2 2M18 18l2 2M4 20l2-2M18 6l2-2"));
        themeIcon.run();
        theme.textProperty().addListener((o, old, value) -> themeIcon.run());
        theme.setOnAction(e -> {
            ThemeManager.setLight(!ThemeManager.isLight());
            Workspace.remember("light", Boolean.toString(ThemeManager.isLight()));
        });
        StackPane.setAlignment(theme, Pos.BOTTOM_RIGHT);
        StackPane.setMargin(theme, new Insets(0, 24, 8, 0));
        var greeting = Ui.label("Kết nối\ndễ dàng.", "auth-wordmark");
        var tagline = Ui.label("Gặp gỡ mọi nơi.", "auth-tagline");
        var brand = Ui.column(14, Ui.label("MiniMeeting", "auth-brand"), greeting, tagline);
        brand.setAlignment(Pos.CENTER_LEFT);
        form.setAlignment(Pos.CENTER);
        form.setMaxWidth(360);
        form.setMinHeight(USE_PREF_SIZE);
        form.getStyleClass().add("auth-form");
        var center = new StackPane(form);
        center.setMinHeight(USE_PREF_SIZE);
        center.setPadding(new Insets(16, 22, 16, 22));
        scroll.setContent(center);
        scroll.setFitToHeight(true);
        scroll.setMinSize(0, 0);
        var slice = new Region();
        slice.getStyleClass().add("auth-slice");
        var panel = new StackPane(scroll, slice, brand);
        var wide = panel.widthProperty().greaterThanOrEqualTo(800);
        slice.visibleProperty().bind(wide);
        brand.visibleProperty().bind(wide);
        var mask = new javafx.scene.shape.Polygon();
        slice.setClip(mask);
        slice.setMouseTransparent(true);
        brand.setMouseTransparent(true);
        javafx.beans.InvalidationListener position = ignored -> {
            double t = slide.get(), w = panel.getWidth(), h = panel.getHeight();
            if (sweeping && (towardSignup ? t >= .5 && step == Step.LOGIN
                    : t <= .5 && step == Step.REGISTER)) {
                switchForm(towardSignup);
            }
            boolean signup = step == Step.REGISTER || step == Step.REGISTER_OTP;
            double left = 1 - ease((t - .08) / .38), right = ease((t - .54) / .38);
            mask.getPoints().setAll(.51 * left * w, 0., (1 - .73 * right) * w, 0.,
                    (1 - .51 * right) * w, h, .72 * left * w, h);
            greeting.setText(signup ? "Chào mừng\ntrở lại!" : "Kết nối\ndễ dàng.");
            tagline.setText(signup ? "Hẹn gặp bạn trong phòng họp." : "Gặp gỡ mọi nơi.");
            brand.setTranslateX(signup ? -.62 * w : 0);
            scroll.setTranslateX(signup && w >= 800 ? .49 * w : 0);
            double distance = signup ? 1 - t : t;
            reveal(form, distance, signup == towardSignup, signup ? 1 : -1);
            reveal(brand, distance, signup == towardSignup, signup ? -1 : 1);
        };
        slide.addListener(position);
        panel.widthProperty().addListener(position);
        panel.heightProperty().addListener(position);
        brand.maxWidthProperty().bind(panel.widthProperty().multiply(.32));
        scroll.maxWidthProperty().bind(javafx.beans.binding.Bindings.when(wide)
                .then(panel.widthProperty().multiply(.51)).otherwise(panel.widthProperty()));
        StackPane.setAlignment(scroll, Pos.CENTER_LEFT);
        StackPane.setAlignment(slice, Pos.CENTER_RIGHT);
        StackPane.setAlignment(brand, Pos.CENTER_RIGHT);
        var clip = new javafx.scene.shape.Rectangle();
        clip.widthProperty().bind(panel.widthProperty());
        clip.heightProperty().bind(panel.heightProperty());
        clip.setArcWidth(28);
        clip.setArcHeight(28);
        panel.setClip(clip);
        var card = new StackPane(panel);
        card.getStyleClass().add("auth-card");
        card.setMinSize(0, 0);
        card.setMaxSize(960, 590);
        StackPane.setMargin(card, new Insets(60, 24, 60, 24));
        var content = new StackPane(card, theme);
        content.setMinHeight(0);
        getChildren().add(content);
        switchForm(false);
    }

    private static SVGPath symbol(String data) {
        var path = new SVGPath();
        path.setContent(data);
        path.getStyleClass().add("auth-symbol");
        return path;
    }

    private void signedIn(AuthResponse response) {
        clearSecrets();
        pending = true;
        form.setDisable(true);
        manager.acceptSession(response);
        submitButton.setText("Đã đăng nhập");
        welcome.setOnFinished(e -> {
            if (!disposed && getScene() != null) manager.afterAuthentication();
        });
        welcome.playFromStart();
    }


    private static double ease(double value) {
        double t = Math.max(0, Math.min(1, value));
        return t * t * (3 - 2 * t);
    }

    private static void reveal(VBox group, double distance, boolean entering, int direction) {
        var rows = group.getChildren();
        for (int i = 0; i < rows.size(); i++) {
            double order = (double) i / Math.max(1, rows.size() - 1);
            double delay = .14 * (entering ? 1 - order : order);
            double hidden = ease((distance - delay) / .28);
            rows.get(i).setOpacity(1 - hidden);
            rows.get(i).setTranslateX(direction * 90 * hidden);
        }
    }

    private void animateSwitch(boolean signup) {
        if (pending || disposed || sweeping) return;
        if (!manager.stage().isShowing()) {
            switchForm(signup);
            return;
        }
        clearSecrets();
        sweeping = true;
        towardSignup = signup;
        scroll.setDisable(true);
        transition.getKeyFrames().setAll(
                new KeyFrame(Duration.ZERO, new KeyValue(slide, signup ? 0. : 1.)),
                new KeyFrame(Duration.millis(1100), new KeyValue(slide, signup ? 1. : 0., Interpolator.LINEAR)));
        transition.setOnFinished(e -> {
            sweeping = false;
            scroll.setDisable(false);
        });
        transition.playFromStart();
    }

    private void switchForm(boolean registering) {
        if (pending || disposed) return;
        pendingEmail = "";
        pendingUsername = "";
        pendingRegistrationChallenge = "";
        beginStep(registering ? Step.REGISTER : Step.LOGIN);
        description(registering ? "Tạo tài khoản" : "Chào mừng bạn",
                "");
        if (!registering) addSavedAccounts();
        addInput(
                "Tên đăng nhập",
                registering
                        ? "Không có khoảng trắng; phân biệt hoa/thường"
                        : "Nhập đúng chữ hoa/thường",
                false,
                "auth-username");
        if (registering) {
            addInput("Tên hiển thị", "Ví dụ: Minh Anh", false, "auth-display-name");
            addInput("Email", "ban@example.com", false, "auth-email");
        }
        addInput(
                "Mật khẩu",
                registering ? "8–128 ký tự, gồm a, A, 0 và !" : "Nhập mật khẩu",
                true,
                "auth-password");
        if (registering)
            addInput("Nhập lại mật khẩu", "Xác nhận mật khẩu", true, "auth-confirm-password");
        if (!registering) {
            Button forgot = Ui.button("Quên mật khẩu?", "auth-link", this::showResetEmail);
            forgot.setId("auth-forgot-password");
            var row = Ui.row(0, forgot);
            row.setAlignment(Pos.CENTER_RIGHT);
            form.getChildren().add(row);
        }
        finishStep(registering ? "Tạo tài khoản" : "Đăng nhập", this::submitCredentials);
        var change = Ui.button(registering ? "Đăng nhập" : "Đăng ký", "auth-link",
                () -> animateSwitch(!registering));
        change.setId("auth-switch");
        var footer = Ui.row(4, Ui.label(registering ? "Đã có tài khoản?" : "Chưa có tài khoản?", "muted"), change);
        footer.setAlignment(Pos.CENTER);
        form.getChildren().add(footer);
    }

    private void addSavedAccounts() {
        var saved = manager.savedSessions();
        if (saved.isEmpty()) return;
        VBox accounts = new VBox(8);
        accounts.setId("auth-saved-accounts");
        accounts.getChildren().add(Ui.label("Đăng nhập nhanh", "auth-saved-label"));
        for (var session : saved) {
            var name = Ui.label(session.displayName(), "auth-saved-name");
            var handle = Ui.label("@" + session.username(), "auth-saved-handle");
            var text = Ui.column(2, name, handle);
            text.setAlignment(Pos.CENTER_LEFT);
            text.setMaxHeight(Region.USE_PREF_SIZE);
            var content = Ui.row(12, Ui.avatar(session.displayName(), 34), text);
            content.setAlignment(Pos.CENTER_LEFT);
            content.setMaxHeight(Region.USE_PREF_SIZE);
            Button resume = new Button();
            resume.setGraphic(content);
            resume.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
            resume.getStyleClass().add("auth-saved-resume");
            resume.setOnAction(e -> resumeSavedSession(session));
            resume.setId("auth-resume-" + session.userId());
            resume.setAccessibleText("Đăng nhập nhanh " + session.displayName() + " (@" + session.username() + ")");
            resume.setMinWidth(0);
            resume.setMaxWidth(Double.MAX_VALUE);
            resume.setMinHeight(Region.USE_PREF_SIZE);
            resume.setPrefHeight(44);
            resume.setMaxHeight(Region.USE_PREF_SIZE);
            HBox.setHgrow(resume, Priority.ALWAYS);
            Button remove =
                    Ui.button(
                            "✕",
                            "auth-saved-remove",
                            () ->
                                    request(
                                            () -> {
                                                try {
                                                    return manager.authClient()
                                                            .logout(session.token());
                                                } catch (java.io.IOException offline) {
                                                    return AuthResponse.error(
                                                            "SERVER_UNAVAILABLE",
                                                            "Đã gỡ khỏi thiết bị. Chưa thể thu hồi"
                                                                + " phiên trên máy chủ do mất kết"
                                                                + " nối.");
                                                } finally {
                                                    manager.removeSavedToken(session.token());
                                                }
                                            },
                                            response -> {
                                                switchForm(false);
                                                if (!response.success())
                                                    showStatus(response.message(), false);
                                            }));
            remove.setId("auth-remove-" + session.userId());
            remove.setAccessibleText("Gỡ tài khoản " + session.username());
            remove.setTooltip(new Tooltip("Gỡ tài khoản khỏi thiết bị này"));
            var card = Ui.row(4, resume, remove);
            card.getStyleClass().add("auth-saved-card");
            card.setAlignment(Pos.CENTER_LEFT);
            accounts.getChildren().add(card);
        }
        var leftLine = new Region();
        leftLine.getStyleClass().add("auth-divider-line");
        HBox.setHgrow(leftLine, Priority.ALWAYS);
        var rightLine = new Region();
        rightLine.getStyleClass().add("auth-divider-line");
        HBox.setHgrow(rightLine, Priority.ALWAYS);
        var divider = Ui.row(12, leftLine, Ui.label("hoặc đăng nhập khác", "auth-divider-text"), rightLine);
        divider.getStyleClass().add("auth-divider");
        divider.setAlignment(Pos.CENTER);
        accounts.getChildren().add(divider);
        form.getChildren().add(accounts);
    }

    public void resumeSavedSession(client.auth.DeviceSessionStore.SavedSession saved) {
        if (pending || disposed) return;
        long current = generation;
        setPending(true);
        manager.resumeSavedSession(
                saved,
                response -> {
                    if (disposed || current != generation) return;
                    setPending(false);
                    if (response.success()) {
                        signedIn(response);
                    } else {
                        if ("SESSION_EXPIRED".equals(response.code())) {
                            manager.removeSavedToken(saved.token());
                            switchForm(false);
                        }
                        showStatus(response.message(), false);
                    }
                },
                failure -> {
                    if (disposed || current != generation) return;
                    setPending(false);
                    showStatus(SceneManager.connectionError(failure), false);
                });
    }

    private void beginStep(Step next) {
        clearSecrets();
        stopCooldown();
        generation++;
        boolean signup = next == Step.REGISTER || next == Step.REGISTER_OTP;
        step = next;
        if (!sweeping) slide.set(signup ? 1 : 0);
        inputs.clear();
        form.getChildren().clear();
        resendButton = null;
        form.setSpacing(next == Step.LOGIN ? 12 : 8);
        scroll.setVvalue(0);
        form.pseudoClassStateChanged(PseudoClass.getPseudoClass("compact"), next != Step.LOGIN);
    }

    private void finishStep(String text, Runnable action) {
        submitText = text;
        submitButton = Ui.button(text, "primary", action);
        submitButton.setId("auth-submit");
        submitButton.setMaxWidth(Double.MAX_VALUE);
        submitButton.setDefaultButton(true);
        form.getChildren().add(submitButton);
    }

    private void addInput(String name, String hint, boolean secret, String id) {
        TextField input = secret ? new PasswordField() : new TextField();
        input.setId(id);
        input.setPromptText(name);
        input.setAccessibleText(name);
        input.setTooltip(new Tooltip(hint));
        input.setMinWidth(0);
        input.setMaxWidth(Double.MAX_VALUE);
        Label error = Ui.label("", "error-text");
        error.setVisible(false);
        error.setManaged(false);
        var icon = symbol(secret ? "M5 10H19V22H5Z M8 10V7A4 4 0 0 1 16 7V10"
                : id.equals("auth-email") ? "M2 5H22V19H2Z M2 5L12 13L22 5"
                : id.equals("auth-otp") ? "M4 8H20M4 16H20M10 3L7 21M17 3L14 21"
                : "M16 7A4 4 0 1 0 8 7A4 4 0 1 0 16 7 M4 22V20A8 8 0 0 1 20 20V22Z");
        var stack = new StackPane(input);
        stack.setMinWidth(0);
        HBox.setHgrow(stack, Priority.ALWAYS);
        HBox line = secret ? Ui.row(12, stack) : Ui.row(12, stack, icon);
        line.getStyleClass().add("auth-field");
        if (secret) {
            TextField plain = new TextField();
            plain.setId(id + "-visible");
            plain.setPromptText(name);
            plain.setAccessibleText(name);
            plain.setMinWidth(0);
            plain.textProperty().bindBidirectional(input.textProperty());
            stack.getChildren().add(plain);
            plain.setVisible(false);
            plain.setManaged(false);
            String eyePath = "M1 12Q12 -4 23 12Q12 28 1 12Z M15 12A3 3 0 1 1 9 12A3 3 0 1 1 15 12";
            Button eye = new Button("", symbol(eyePath));
            eye.getStyleClass().add("auth-eye");
            eye.setId(id + "-eye");
            eye.setAccessibleText("Hiện mật khẩu");
            eye.setTooltip(new Tooltip("Hiện mật khẩu"));
            eye.setOnAction(e -> {
                boolean reveal = !plain.isVisible();
                TextField source = reveal ? input : plain;
                TextField target = reveal ? plain : input;
                int caret = source.getCaretPosition();
                source.setVisible(false);
                source.setManaged(false);
                target.setVisible(true);
                target.setManaged(true);
                target.requestFocus();
                target.positionCaret(caret);
                eye.setGraphic(symbol(eyePath + (reveal ? " M3 3L21 21" : "")));
                eye.setAccessibleText(reveal ? "Ẩn mật khẩu" : "Hiện mật khẩu");
                eye.getTooltip().setText(eye.getAccessibleText());
            });
            line.getChildren().add(eye);
            input.getProperties().put("plain", plain);
        }
        input.textProperty()
                .addListener(
                        (obs, old, text) -> {
                            input.pseudoClassStateChanged(
                                    PseudoClass.getPseudoClass("error"), false);
                            if (input.getProperties().get("plain") instanceof TextField plain)
                                plain.pseudoClassStateChanged(
                                        PseudoClass.getPseudoClass("error"), false);
                            error.setVisible(false);
                            error.setManaged(false);
                        });
        var group = Ui.column(4, line, error);
        if (step == Step.LOGIN && !secret) VBox.setMargin(group, new Insets(0, 0, 6, 0));
        form.getChildren().add(group);
        inputs.add(new Input(input, error));
    }

    private void addOtp() {
        addInput("Mã OTP", "Nhập 6 chữ số trong email", false, "auth-otp");
        inputs.getLast()
                .field
                .setTextFormatter(
                        new TextFormatter<String>(
                                change ->
                                        change.getControlNewText().matches("[0-9]{0,6}")
                                                ? change
                                                : null));
    }

    private void submitCredentials() {
        if (pending || disposed) return;
        boolean registering = step == Step.REGISTER;
        String username = inputs.getFirst().field.getText();
        String password = inputs.get(registering ? 3 : 1).field.getText();
        String usernameError =
                registering
                        ? AuthValidation.registrationUsernameError(username)
                        : AuthValidation.loginUsernameError(username);
        String passwordError =
                registering
                        ? AuthValidation.registrationPasswordError(password)
                        : AuthValidation.loginPasswordError(password);
        boolean valid = usernameError == null && passwordError == null;
        if (usernameError != null) fail(inputs.getFirst(), usernameError);
        if (passwordError != null) fail(inputs.get(registering ? 3 : 1), passwordError);
        String displayName = registering ? inputs.get(1).field.getText().strip() : "";
        String email = registering ? inputs.get(2).field.getText().strip() : "";
        if (registering) {
            valid = validate(inputs.get(1), displayName, 100, "Tên hiển thị") && valid;
            valid = validateEmail(inputs.get(2), email) && valid;
            if (!password.equals(inputs.get(4).field.getText())) {
                fail(inputs.get(4), "Mật khẩu xác nhận chưa khớp.");
                valid = false;
            }
        }
        if (!valid) return;
        request(
                () ->
                        registering
                                ? manager.authClient()
                                        .register(username, displayName, email, password)
                                : manager.authClient()
                                        .login(username, password, manager.clientInfo()),
                response -> {
                    if (!response.success()) {
                        showStatus(response.message(), false);
                        return;
                    }
                    clearSecrets();
                    if (registering) {
                        if ("OTP_REQUIRED".equals(response.code())) {
                            if (response.registrationChallenge() == null
                                    || response.registrationChallenge().isBlank()) {
                                showStatus(
                                        "Máy chủ trả về yêu cầu xác minh không hợp lệ. Vui lòng"
                                                + " đăng ký lại.",
                                        false);
                                return;
                            }
                            pendingEmail = email;
                            pendingUsername = username;
                            pendingRegistrationChallenge = response.registrationChallenge();
                            showRegistrationOtp();
                            startCooldown();
                            showStatus(response.message(), true);
                        } else
                            registrationComplete(
                                    username); // Compatibility with explicitly injected legacy
                        // servers.
                    } else {
                        if (response.user() == null
                                || response.token() == null
                                || response.token().isBlank()) {
                            showStatus(
                                    "Máy chủ trả về phiên đăng nhập không hợp lệ. Vui lòng thử"
                                            + " lại.",
                                    false);
                            return;
                        }
                        signedIn(response);
                    }
                });
    }

    private void showRegistrationOtp() {
        beginStep(Step.REGISTER_OTP);
        description(
                "Xác minh email",
                "Nhập mã được gửi đến "
                        + pendingEmail
                        + ". Tài khoản được tạo sau khi xác minh thành công.");
        addOtp();
        finishStep(
                "Xác minh và tạo tài khoản",
                () -> {
                    if (!validateOtp(inputs.getFirst())) return;
                    String otp = inputs.getFirst().field.getText();
                    String email = pendingEmail;
                    String username = pendingUsername;
                    String challenge = pendingRegistrationChallenge;
                    request(
                            () -> manager.authClient().verifyRegistration(email, otp, challenge),
                            response -> {
                                if (response.success()) {
                                    registrationComplete(username);
                                }
                                else showStatus(response.message(), false);
                            });
                });
        String resendEmail = pendingEmail, resendChallenge = pendingRegistrationChallenge;
        addResend(() -> manager.authClient().resendRegistrationOtp(resendEmail, resendChallenge));
        addBack("Quay lại đăng ký", () -> switchForm(true));
    }

    private void registrationComplete(String username) {
        switchForm(false);
        inputs.getFirst().field.setText(username);
        showStatus("Tạo tài khoản thành công. Bạn có thể đăng nhập ngay.", true);
        inputs.get(1).field.requestFocus();
    }

    /** Open the existing recovery form after the manager has revoked any authenticated session. */
    public void showPasswordReset() {
        showResetEmail();
    }

    private void showResetEmail() {
        if (pending || disposed) return;
        pendingEmail = "";
        pendingUsername = "";
        pendingRegistrationChallenge = "";
        beginStep(Step.RESET_EMAIL);
        description("Quên mật khẩu", "Nhập email đã đăng ký để nhận mã đặt lại mật khẩu.");
        addInput("Email", "ban@example.com", false, "auth-email");
        finishStep(
                "Gửi mã OTP",
                () -> {
                    String email = inputs.getFirst().field.getText().strip();
                    if (!validateEmail(inputs.getFirst(), email)) return;
                    request(
                            () -> manager.authClient().requestPasswordReset(email),
                            response -> {
                                if (!response.success()) {
                                    showStatus(response.message(), false);
                                    return;
                                }
                                pendingEmail = email;
                                showResetPassword();
                                startCooldown();
                                showStatus(response.message(), true);
                            });
                });
        addBack("Quay lại đăng nhập", () -> switchForm(false));
    }

    private void showResetPassword() {
        beginStep(Step.RESET_PASSWORD);
        description("Đặt lại mật khẩu", "OTP cho " + pendingEmail + ". Kiểm tra cả thư rác.");
        addOtp();
        addInput("Mật khẩu mới", "8–128 ký tự, gồm a, A, 0 và !", true, "auth-new-password");
        addInput("Nhập lại mật khẩu mới", "Xác nhận mật khẩu mới", true, "auth-confirm-password");
        finishStep(
                "Đổi mật khẩu",
                () -> {
                    boolean valid = validateOtp(inputs.getFirst());
                    String password = inputs.get(1).field.getText();
                    String passwordError = AuthValidation.registrationPasswordError(password);
                    if (passwordError != null) {
                        fail(inputs.get(1), passwordError);
                        valid = false;
                    }
                    if (!password.equals(inputs.get(2).field.getText())) {
                        fail(inputs.get(2), "Mật khẩu xác nhận chưa khớp.");
                        valid = false;
                    }
                    if (!valid) return;
                    String otp = inputs.getFirst().field.getText();
                    String email = pendingEmail;
                    request(
                            () -> manager.authClient().resetPassword(email, otp, password),
                            response -> {
                                if (!response.success()) {
                                    showStatus(response.message(), false);
                                    return;
                                }
                                switchForm(false);
                                showStatus(
                                        "Đổi mật khẩu thành công. Hãy đăng nhập bằng mật khẩu mới.",
                                        true);
                            });
                });
        String resendEmail = pendingEmail;
        addResend(() -> manager.authClient().requestPasswordReset(resendEmail));
        Button changeEmail = Ui.button("Đổi email", "small-button", this::showResetEmail);
        Button backToLogin =
                Ui.button("Quay lại đăng nhập", "small-button", () -> switchForm(false));
        form.getChildren().remove(resendButton);
        var recoveryLinks = new FlowPane(6, 4, resendButton, changeEmail, backToLogin);
        recoveryLinks.setAlignment(Pos.CENTER);
        form.getChildren().add(recoveryLinks);
    }

    private void description(String title, String detail) {
        Label body = Ui.label(detail, "muted");
        body.setWrapText(true);
        body.setTextAlignment(javafx.scene.text.TextAlignment.CENTER);
        form.getChildren().add(Ui.label(title, "auth-heading"));
        if (!detail.isEmpty()) form.getChildren().add(body);
    }

    private void addBack(String text, Runnable action) {
        form.getChildren().add(Ui.button(text, "small-button", action));
    }

    private void addResend(Callable<AuthResponse> operation) {
        resendButton =
                Ui.button(
                        "Gửi lại mã",
                        "small-button",
                        () -> {
                            if (pending || disposed || System.nanoTime() < resendAfter) return;
                            request(
                                    operation,
                                    response -> {
                                        if (response.success()) {
                                            inputs.getFirst().field.clear();
                                            startCooldown();
                                        }
                                        showStatus(response.message(), response.success());
                                    });
                        });
        resendButton.setId("auth-resend-otp");
        form.getChildren().add(resendButton);
    }

    private void startCooldown() {
        stopCooldown();
        resendAfter = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        updateCooldown();
        cooldown = new Timeline(new KeyFrame(Duration.seconds(1), event -> updateCooldown()));
        cooldown.setCycleCount(Timeline.INDEFINITE);
        cooldown.play();
    }

    private void updateCooldown() {
        if (resendButton == null || disposed) {
            stopCooldown();
            return;
        }
        long seconds =
                Math.max(0, (resendAfter - System.nanoTime() + 999_999_999L) / 1_000_000_000L);
        resendButton.setText(seconds > 0 ? "Gửi lại mã (" + seconds + "s)" : "Gửi lại mã");
        resendButton.setDisable(seconds > 0);
        if (seconds == 0) stopCooldown();
    }

    private void stopCooldown() {
        if (cooldown != null) {
            cooldown.stop();
            cooldown = null;
        }
    }

    private void request(Callable<AuthResponse> operation, Consumer<AuthResponse> success) {
        if (pending || disposed) return;
        long current = generation;
        setPending(true);
        manager.runAuthRequest(
                operation,
                response -> {
                    if (disposed || current != generation) return;
                    setPending(false);
                    success.accept(response);
                },
                failure -> {
                    if (disposed || current != generation) return;
                    setPending(false);
                    showStatus(SceneManager.connectionError(failure), false);
                });
    }

    private boolean validateEmail(Input input, String email) {
        if (email.isBlank()) {
            fail(input, "Vui lòng nhập email để nhận mã OTP.");
            return false;
        }
        if (email.length() > 255 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")) {
            fail(input, "Email chưa đúng định dạng hoặc vượt quá 255 ký tự.");
            return false;
        }
        return true;
    }

    private boolean validateOtp(Input input) {
        if (!input.field.getText().matches("[0-9]{6}")) {
            fail(input, "Mã OTP phải gồm 6 chữ số.");
            return false;
        }
        return true;
    }

    private boolean validate(Input input, String value, int limit, String name) {
        if (value.isBlank()) {
            fail(input, "Vui lòng điền thông tin này.");
            return false;
        }
        if (value.length() > limit) {
            fail(input, name + " không được vượt quá " + limit + " ký tự.");
            return false;
        }
        return true;
    }

    private void setPending(boolean value) {
        pending = value;
        form.setDisable(value);
        if (value) {
            var spinner = new ProgressIndicator();
            spinner.setMaxSize(18, 18);
            submitButton.setGraphic(spinner);
        } else submitButton.setGraphic(null);
        submitButton.setText(value ? "Đang xử lý…" : submitText);
    }

    private void showStatus(String message, boolean success) {
        String detail = message == null || message.isBlank()
                ? "Không thể thực hiện yêu cầu. Vui lòng thử lại." : message;
        if (success) ToastLayer.on(this).success("Thành công", detail);
        else {
            ToastLayer.on(this).error(detail);
        }
    }

    public void clearSecrets() {
        for (Input input : inputs)
            if (input.field instanceof PasswordField || "auth-otp".equals(input.field.getId()))
                input.field.clear();
    }

    public void dispose() {
        disposed = true;
        welcome.stop();
        transition.stop();
        generation++;
        clearSecrets();
        stopCooldown();
        pendingEmail = "";
        pendingUsername = "";
        pendingRegistrationChallenge = "";
    }

    private void fail(Input input, String message) {
        input.field.pseudoClassStateChanged(PseudoClass.getPseudoClass("error"), true);
        if (input.field.getProperties().get("plain") instanceof TextField plain)
            plain.pseudoClassStateChanged(PseudoClass.getPseudoClass("error"), true);
        input.error.setText(message);
        input.error.setVisible(true);
        input.error.setManaged(true);
    }

    private record Input(TextField field, Label error) {}
}
