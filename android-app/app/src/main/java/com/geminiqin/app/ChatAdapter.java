package com.geminiqin.app;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/**
 * Gemini-styled RTL chat ListView adapter for 240x320 QVGA screens.
 */
public class ChatAdapter extends BaseAdapter {

    private final LayoutInflater inflater;
    private final List<ChatMessage> messages;
    private long playingMessageId = -1;

    public ChatAdapter(Context context, List<ChatMessage> messages) {
        this.inflater = LayoutInflater.from(context);
        this.messages = messages;
    }

    public void setPlayingMessageId(long msgId) {
        this.playingMessageId = msgId;
        notifyDataSetChanged();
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
        return 2;
    }

    @Override
    public int getItemViewType(int position) {
        return messages.get(position).type == ChatMessage.TYPE_USER ? 0 : 1;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        ChatMessage msg = messages.get(position);

        if (msg.type == ChatMessage.TYPE_USER) {
            if (convertView == null) {
                convertView = inflater.inflate(R.layout.item_user_message, parent, false);
            }
            TextView tv = (TextView) convertView.findViewById(R.id.tv_user_text);
            tv.setText(msg.text);
            return convertView;
        }

        if (convertView == null) {
            convertView = inflater.inflate(R.layout.item_gemini_message, parent, false);
        }

        GeminiSparkleView sparkle = (GeminiSparkleView) convertView.findViewById(R.id.iv_sparkle);
        TextView tvText = (TextView) convertView.findViewById(R.id.tv_gemini_text);
        TextView tvVoiceBadge = (TextView) convertView.findViewById(R.id.tv_voice_badge);

        boolean isPending = (msg.type == ChatMessage.TYPE_GEMINI_STATUS);
        sparkle.setAnimating(isPending);

        tvText.setText(msg.text != null ? msg.text : "");
        tvText.setTextColor(isPending ? 0xFFA8C7FA : 0xFFE3E3E3);

        if (msg.type == ChatMessage.TYPE_GEMINI_VOICE && msg.hasAudio()) {
            tvVoiceBadge.setVisibility(View.VISIBLE);
            boolean isPlaying = (msg.id == playingMessageId);
            String label = isPlaying
                    ? String.format(Locale.US, "■ עוצר (%d ש')", msg.durationSec)
                    : String.format(Locale.US, "▶ השמע הקלטה (%d ש')", msg.durationSec);
            tvVoiceBadge.setText(label);
        } else {
            tvVoiceBadge.setVisibility(View.GONE);
        }

        return convertView;
    }
}
