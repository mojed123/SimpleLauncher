package com.simple.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.telephony.SmsMessage;
import android.util.Log;

/**
 * 短信接收：监听 android.provider.Telephony.SMS_RECEIVED 广播，
 * 解析 PDU 得到发送号码 / 正文 / 时间，交给 SmsForwarder 转发与记录。
 */
public class SmsReceiver extends BroadcastReceiver {

    private static final String TAG = "SmsReceiver";
    private static final String ACTION_SMS = "android.provider.Telephony.SMS_RECEIVED";

    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null || !ACTION_SMS.equals(intent.getAction())) return;
        try {
            Object[] pdus = (Object[]) intent.getExtras().get("pdus");
            if (pdus == null || pdus.length == 0) return;

            StringBuilder text = new StringBuilder();
            String sender = "";
            long time = 0;
            for (Object pdu : pdus) {
                SmsMessage msg = SmsMessage.createFromPdu((byte[]) pdu);
                if (msg == null) continue;
                String addr = msg.getDisplayOriginatingAddress();
                if (addr != null && !addr.isEmpty()) sender = addr;
                time = msg.getTimestampMillis();
                String b = msg.getMessageBody();
                if (b != null) text.append(b);
            }

            final String from = sender;
            final String body = text.toString();
            final long ts = time == 0 ? System.currentTimeMillis() : time;

            // goAsync 让接收器在后台线程存活，转发（网络请求）不阻塞主线程
            final PendingResult pending = goAsync();
            final Context app = context.getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        SmsForwarder.onSmsReceived(app, from, body, ts);
                    } catch (Exception e) {
                        Log.w(TAG, "转发短信异常", e);
                    } finally {
                        pending.finish();
                    }
                }
            }, "SmsForward").start();
        } catch (Exception e) {
            Log.w(TAG, "解析短信失败", e);
        }
    }
}
