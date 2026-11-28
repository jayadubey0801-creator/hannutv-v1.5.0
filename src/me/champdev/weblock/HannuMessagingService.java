package me.champdev.weblock;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

/**
 * Receives what is sent from Firebase while the app is open, and every "data" message (even with the app closed).
 * It goes in the 24 hour list (the bell in Settings) and in the phone's notification bar.
 * Title and text are read from the notification part, or from the data keys "title" and "body" ("message" also works for the text).
 */
public class HannuMessagingService extends FirebaseMessagingService {
    @Override public void onMessageReceived(RemoteMessage m) {
        String title = null, body = null;
        RemoteMessage.Notification n = m.getNotification();
        if (n != null) {
            title = n.getTitle();
            body = n.getBody();
        }
        Map<String, String> d = m.getData();
        if (title == null || title.isEmpty()) title = d.get("title");
        if (body == null || body.isEmpty()) body = d.containsKey("body") ? d.get("body") : d.get("message");
        boolean noTitle = title == null || title.isEmpty(), noBody = body == null || body.isEmpty();
        if (noTitle && noBody) return;   // nothing to show (a silent data message for something else)
        if (noTitle) title = "HANNUTV";
        if (noBody) body = "";
        long now = System.currentTimeMillis();   // 24 hours count from the moment it arrives here, not from when it was sent
        String id = m.getMessageId() != null ? "msg:" + m.getMessageId() : "t:" + now;
        HannuNotifs.save(this, id, title, body, now);
        HannuNotifs.show(this, title, body, id);
    }
}
