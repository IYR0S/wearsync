package com.geminiqin.app;

import android.content.Context;
import android.media.MediaPlayer;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * RTL Hebrew chat stream adapter with full Light & Dark Gemini Mobile theming.
 */
public final class ChatAdapter extends BaseAdapter {

    private final Context context;
    private final LayoutInflater inflater;
    private final List<ChatMessage> messages = new ArrayList<ChatMessage>();

    private ThemeHelper theme = ThemeHelper.of(true);
    private MediaPlayer mediaPlayer;
    private long playingMessageId = -1L;

    public ChatAdapter(Context context) {
        this.context = context;
        this.inflater = LayoutInflater.from(context);
    }

    public void applyTheme(ThemeHelper theme) {
        this.theme = theme;
        notifyDataSetChanged();
    }

    public void setMessages(List<ChatMessage> list) {
        messages.clear();
        if (list != null) {
            messages.addAll(list);
        }
        notifyDataSetChanged();
    }

    public void addMessage(ChatMessage msg) {
        if (msg != null) {
            messages.add(msg);
            notifyDataSetChanged();
        }
    }

    @Override
    public int getCount() {
        return messages.size();
    }

    @Override
    public ChatMessage getItem(int position) {
        return messages.get(position);
    }

    @Override
    public long getItemId(int position) {
        return messages.get(position).id;
    }

    @Override
    public int getViewTypeCount() {
        return 3;
    }

    @Override
    public int getItemViewType(int position) {
        return messages.get(position).type;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        final ChatMessage msg = messages.get(position);
        int viewType = msg.type;

        if (viewType == ChatMessage.TYPE_USER) {
            View v = convertView;
            if (v == null) {
                v = inflater.inflate(R.layout.item_message_user, parent, false);
            }
            TextView txt = (TextView) v.findViewById(R.id.txt_user_message);
            txt.setText(msg.text);
            txt.setTextColor(theme.textPrimary);
            txt.setBackground(theme.makeUserBubble(context));
            return v;
        }

        if (viewType == ChatMessage.TYPE_AI_VOICE) {
            View v = convertView;
            if (v == null) {
                v = inflater.inflate(R.layout.item_message_voice, parent, false);
            }
            View pill = v.findViewById(R.id.voice_pill_container);
            TextView icon = (TextView) v.findViewById(R.id.txt_voice_play_icon);
            TextView label = (TextView) v.findViewById(R.id.txt_voice_label);
            TextView duration = (TextView) v.findViewById(R.id.txt_voice_duration);
            GeminiSparkleView sparkle = (GeminiSparkleView) v.findViewById(R.id.voice_sparkle);

            pill.setBackground(theme.makeFocusablePill(
                    context, theme.surface, theme.surfacePressed, theme.divider, 16f));

            boolean isPlaying = (msg.id == playingMessageId);
            icon.setText(isPlaying ? "■" : "▶");
            icon.setTextColor(isPlaying ? 0xFFFFFFFF : theme.accent);
            icon.setBackground(theme.makeOvalButton(
                    context, isPlaying ? theme.recordRed : theme.accentSoft, theme.accentSoft));

            sparkle.setAnimating(isPlaying);
            label.setTextColor(theme.textPrimary);
            if (msg.text != null && !msg.text.isEmpty()) {
                label.setText(msg.text);
            } else {
                label.setText(R.string.voice_message_label);
            }
            duration.setTextColor(theme.textSecondary);
            duration.setText(msg.getFormattedDuration());
            return v;
        }

        // TYPE_AI_TEXT
        View v = convertView;
        if (v == null) {
            v = inflater.inflate(R.layout.item_message_ai, parent, false);
        }
        View container = v.findViewById(R.id.ai_item_container);
        container.setBackground(theme.makeFocusablePill(
                context, 0x00000000, theme.surface, 0, 12f));
        TextView txt = (TextView) v.findViewById(R.id.txt_ai_message);
        txt.setTextColor(theme.textPrimary);
        txt.setText(msg.text);
        return v;
    }

    public void toggleVoicePlayback(ChatMessage msg) {
        if (msg == null || !msg.isVoice()) {
            return;
        }
        if (playingMessageId == msg.id) {
            stopPlayback();
            return;
        }
        stopPlayback();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(msg.audioPath);
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer player) {
                    stopPlayback();
                }
            });
            mp.prepare();
            mp.start();
            mediaPlayer = mp;
            playingMessageId = msg.id;
            notifyDataSetChanged();
        } catch (Exception ignored) {
            stopPlayback();
        }
    }

    public void stopPlayback() {
        if (mediaPlayer != null) {
            try {
                if (mediaPlayer.isPlaying()) {
                    mediaPlayer.stop();
                }
            } catch (Exception ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Exception ignored) {
            }
            mediaPlayer = null;
        }
        if (playingMessageId != -1L) {
            playingMessageId = -1L;
            notifyDataSetChanged();
        }
    }
}
