package org.levimc.launcher.core.mods.inbuilt.overlay;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

import org.json.JSONObject;

import java.util.concurrent.TimeUnit;

public final class CraftersGptChatView extends LinearLayout {
    private static final String SOCKET_URL = "wss://craftersgpt.wisp.uno/ws";
    private static final int COLOR_BACKGROUND = Color.rgb(20, 22, 26);
    private static final int COLOR_PANEL = Color.rgb(31, 34, 40);
    private static final int COLOR_USER = Color.rgb(43, 68, 93);
    private static final int COLOR_TEXT = Color.rgb(239, 242, 247);
    private static final int COLOR_MUTED = Color.rgb(160, 169, 181);
    private static final int COLOR_ACCENT = Color.rgb(116, 175, 132);

    private final Activity activity;
    private final OkHttpClient client;
    private final LinearLayout messages;
    private final ScrollView scrollView;
    private final TextView connectionStatus;
    private final EditText messageInput;
    private final TextView sendButton;

    private WebSocket webSocket;
    private boolean connecting;
    private boolean connected;

    public CraftersGptChatView(Activity activity) {
        super(activity);
        this.activity = activity;
        setOrientation(VERTICAL);
        setPadding(dp(12), dp(10), dp(12), dp(10));
        setBackgroundColor(COLOR_BACKGROUND);

        client = new OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .build();

        connectionStatus = new TextView(activity);
        connectionStatus.setText("Not connected");
        connectionStatus.setTextColor(COLOR_MUTED);
        connectionStatus.setTextSize(11);
        connectionStatus.setPadding(dp(4), dp(2), dp(4), dp(9));
        addView(connectionStatus, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scrollView = new ScrollView(activity);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(false);
        messages = new LinearLayout(activity);
        messages.setOrientation(VERTICAL);
        messages.setPadding(dp(2), dp(4), dp(2), dp(10));
        scrollView.addView(messages, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LayoutParams scrollParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        addView(scrollView, scrollParams);

        LinearLayout composer = new LinearLayout(activity);
        composer.setOrientation(HORIZONTAL);
        composer.setGravity(Gravity.CENTER_VERTICAL);
        composer.setPadding(dp(8), dp(6), dp(6), dp(6));
        composer.setBackground(rounded(COLOR_PANEL, 12));
        LayoutParams composerParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        composerParams.topMargin = dp(9);
        addView(composer, composerParams);

        messageInput = new EditText(activity);
        messageInput.setSingleLine(true);
        messageInput.setTextSize(14);
        messageInput.setTextColor(COLOR_TEXT);
        messageInput.setHintTextColor(COLOR_MUTED);
        messageInput.setHint("Ask CraftersGPT...");
        messageInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        messageInput.setImeOptions(EditorInfo.IME_ACTION_SEND);
        messageInput.setBackgroundColor(Color.TRANSPARENT);
        messageInput.setPadding(dp(5), dp(8), dp(5), dp(8));
        composer.addView(messageInput, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sendButton = new TextView(activity);
        sendButton.setText("Send");
        sendButton.setTextColor(Color.WHITE);
        sendButton.setTextSize(13);
        sendButton.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        sendButton.setGravity(Gravity.CENTER);
        sendButton.setPadding(dp(15), dp(10), dp(15), dp(10));
        sendButton.setBackground(rounded(COLOR_ACCENT, 9));
        sendButton.setEnabled(false);
        sendButton.setAlpha(0.45f);
        composer.addView(sendButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sendButton.setOnClickListener(v -> sendCurrentMessage());
        messageInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentMessage();
                return true;
            }
            return false;
        });

        addMessage("CraftersGPT", "Ask me anything about CraftersMC.", false);
    }

    public void attachTo(FrameLayout container) {
        ViewGroup parent = (ViewGroup) getParent();
        if (parent != null) parent.removeView(this);
        container.removeAllViews();
        container.addView(this, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    public void connect() {
        if (connected || connecting || activity.isFinishing() || activity.isDestroyed()) return;
        connecting = true;
        setConnectionStatus("Connecting to CraftersGPT...");
        Request request = new Request.Builder().url(SOCKET_URL).build();
        webSocket = client.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket socket, Response response) {
                if (webSocket != socket) {
                    socket.close(1000, "Obsolete connection");
                    return;
                }
                connecting = false;
                connected = true;
                runOnUi(() -> {
                    setConnectionStatus("Connected · waiting for server");
                    setSendEnabled(true);
                });
            }

            @Override
            public void onMessage(WebSocket socket, String text) {
                handleServerMessage(text);
            }

            @Override
            public void onFailure(WebSocket socket, Throwable error, Response response) {
                boolean isCurrent = webSocket == socket;
                if (isCurrent) {
                    connecting = false;
                    connected = false;
                    webSocket = null;
                    runOnUi(() -> {
                        setConnectionStatus("Connection failed. Tap CraftersGPT to retry.");
                        setSendEnabled(false);
                        addMessage("CraftersGPT", "Couldn't connect: "
                                + (error.getMessage() == null ? "unknown error" : error.getMessage()), false);
                    });
                }
            }

            @Override
            public void onClosed(WebSocket socket, int code, String reason) {
                if (webSocket == socket) {
                    connecting = false;
                    connected = false;
                    webSocket = null;
                    runOnUi(() -> {
                        setConnectionStatus("Disconnected");
                        setSendEnabled(false);
                    });
                }
            }
        });
    }

    private void handleServerMessage(String raw) {
        try {
            JSONObject data = new JSONObject(raw);
            String type = data.optString("type", "");
            if ("connected".equals(type)) {
                runOnUi(() -> {
                    String message = data.optString("message", "Connected to CraftersGPT.");
                    setConnectionStatus(message);
                    setSendEnabled(connected);
                });
            } else if ("status".equals(type)) {
                String message = data.optString("message", "Working...");
                runOnUi(() -> setConnectionStatus(message));
            } else if ("answer".equals(type)) {
                String answer = data.optString("answer", "");
                runOnUi(() -> {
                    setConnectionStatus("Connected");
                    addMessage("CraftersGPT", answer.isEmpty()
                            ? "The server returned an empty answer." : answer, false);
                });
            }
        } catch (Exception ignored) {
            runOnUi(() -> setConnectionStatus("Received an unreadable server response"));
        }
    }

    private void sendCurrentMessage() {
        String question = messageInput.getText().toString().trim();
        if (question.isEmpty() || !connected || webSocket == null) return;

        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "question");
            payload.put("question", question);
            if (webSocket.send(payload.toString())) {
                addMessage("You", question, true);
                messageInput.setText("");
                setConnectionStatus("CraftersGPT is thinking...");
            } else {
                setConnectionStatus("Message wasn't sent. Reconnect and try again.");
            }
        } catch (Exception error) {
            setConnectionStatus("Couldn't prepare the message");
        }
    }

    public void disconnect() {
        connecting = false;
        connected = false;
        WebSocket current = webSocket;
        webSocket = null;
        if (current != null) current.close(1000, "Menu section closed");
        setSendEnabled(false);
        if (connectionStatus != null) setConnectionStatus("Disconnected");
    }

    private void addMessage(String author, String text, boolean userMessage) {
        if (text == null) text = "";
        LinearLayout wrapper = new LinearLayout(activity);
        wrapper.setOrientation(VERTICAL);
        wrapper.setGravity(userMessage ? Gravity.END : Gravity.START);
        LayoutParams wrapperParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wrapperParams.bottomMargin = dp(10);
        messages.addView(wrapper, wrapperParams);

        TextView authorView = new TextView(activity);
        authorView.setText(author);
        authorView.setTextColor(userMessage ? COLOR_ACCENT : COLOR_MUTED);
        authorView.setTextSize(10);
        authorView.setPadding(dp(5), 0, dp(5), dp(3));
        wrapper.addView(authorView);

        TextView body = new TextView(activity);
        body.setText(text);
        body.setTextColor(COLOR_TEXT);
        body.setTextSize(13);
        body.setLineSpacing(dp(2), 1f);
        body.setPadding(dp(11), dp(9), dp(11), dp(9));
        body.setBackground(rounded(userMessage ? COLOR_USER : COLOR_PANEL, 10));
        body.setMaxWidth(dp(560));
        wrapper.addView(body, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }

    private void setConnectionStatus(String status) {
        if (connectionStatus != null) connectionStatus.setText(status);
    }

    private void setSendEnabled(boolean enabled) {
        if (sendButton == null) return;
        sendButton.setEnabled(enabled);
        sendButton.setAlpha(enabled ? 1f : 0.45f);
    }

    private void runOnUi(Runnable action) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        activity.runOnUiThread(action);
    }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
