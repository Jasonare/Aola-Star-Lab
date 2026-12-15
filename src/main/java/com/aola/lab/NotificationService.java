package com.aola.lab;

import com.aola.lab.Model.Comment;
import com.aola.lab.Model.InteractionNotification;
import com.aola.lab.Model.Post;
import com.aola.lab.Model.User;
import com.aola.lab.Repositories.InteractionNotifications;
import com.aola.lab.Repositories.Users;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class NotificationService {
    private final InteractionNotifications notifications;
    private final Users users;

    public NotificationService(InteractionNotifications notifications, Users users) {
        this.notifications = notifications;
        this.users = users;
    }

    public void like(Post post, User recipient, User actor) {
        if (sameUser(recipient, actor)) {
            return;
        }
        InteractionNotification notification = new InteractionNotification();
        notification.setPost(post);
        notification.setRecipient(recipient);
        notification.setActor(actor);
        notification.setType(InteractionNotification.Type.LIKE);
        notifications.save(notification);
    }

    public void comment(Post post, User recipient, User actor, Comment comment) {
        if (sameUser(recipient, actor)) {
            return;
        }
        InteractionNotification notification = new InteractionNotification();
        notification.setPost(post);
        notification.setRecipient(recipient);
        notification.setActor(actor);
        notification.setComment(comment);
        notification.setType(InteractionNotification.Type.COMMENT);
        notification.setCreatedAt(comment.getCreatedAt());
        notifications.save(notification);
    }

    @Transactional(readOnly = true)
    public long unreadCount(User user) {
        return notifications.countByRecipientAndReadAtIsNull(user);
    }

    @Transactional(readOnly = true)
    public List<NotificationView> inbox(User user, InteractionNotification.Type requestedType) {
        InteractionNotification.Type type = requestedType == InteractionNotification.Type.LIKE
                ? InteractionNotification.Type.LIKE : InteractionNotification.Type.COMMENT;
        return notifications.findInbox(user, type, PageRequest.of(0, 60)).stream().map(this::view).toList();
    }

    /** 单条确认不会把同一页面中收到的新互动一并标为已读。 */
    public long confirm(User user, Long id) {
        InteractionNotification notification = notifications.findByIdAndRecipient(id, user)
                .orElseThrow(() -> new IllegalArgumentException("通知不存在或无权操作"));
        markRead(notification);
        notifications.flush();
        return notifications.countByRecipientAndReadAtIsNull(user);
    }

    public long confirmAll(User user, InteractionNotification.Type type) {
        User recipient = users.findById(user.getId())
                .orElseThrow(() -> new IllegalArgumentException("用户不存在"));
        LocalDateTime now = LocalDateTime.now();
        for (Long id : notifications.findIdsForRecipientAndType(recipient, type)) {
            InteractionNotification notification = notifications.findByIdAndRecipient(id, recipient)
                    .orElseThrow(() -> new IllegalArgumentException("通知不存在或无权操作"));
            if (notification.getReadAt() == null) {
                notification.setReadAt(now);
            }
        }
        notifications.flush();
        return notifications.countByRecipientAndReadAtIsNull(recipient);
    }

    @Transactional(readOnly = true)
    public long badge(User user, InteractionNotification.Type type) {
        return notifications.countByRecipientAndTypeAndReadAtIsNull(user, type);
    }

    private void markRead(InteractionNotification notification) {
        if (notification.getReadAt() == null) {
            notification.setReadAt(LocalDateTime.now());
        }
    }

    private NotificationView view(InteractionNotification notification) {
        String title = switch (notification.getType()) {
            case LIKE -> "赞了你的" + kindLabel(notification.getPost().getKind()) + "《"
                    + notification.getPost().getTitle() + "》";
            case COMMENT -> "评论了你的" + kindLabel(notification.getPost().getKind()) + "《"
                    + notification.getPost().getTitle() + "》";
        };
        return new NotificationView(notification.getId(), notification.getType(), title,
                notification.getActor().getUsername(), notification.getPost().getTitle(),
                notification.getComment() == null ? null : notification.getComment().getBody(),
                notification.getPost().getId(), notification.getComment() != null,
                notification.getCreatedAt(), notification.getReadAt());
    }

    private static String kindLabel(com.aola.lab.Model.Kind kind) {
        return switch (kind) {
            case DISCUSSION -> "帖子";
            case BLOG -> "文章";
            case VIDEO -> "视频";
        };
    }

    private static boolean sameUser(User first, User second) {
        return first.getId().equals(second.getId());
    }

    public record NotificationView(Long id, InteractionNotification.Type type, String title,
            String actorName, String targetTitle, String commentBody, Long postId, boolean reply,
            LocalDateTime createdAt, LocalDateTime readAt) {
    }
}
