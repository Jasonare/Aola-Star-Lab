package com.aola.lab;

import java.util.List;
import java.util.Optional;
import java.time.LocalDateTime;

import com.aola.lab.Model.ActivityRedeemCode;
import com.aola.lab.Model.ActivityScore;
import com.aola.lab.Model.Comment;
import com.aola.lab.Model.Folder;
import com.aola.lab.Model.Friendship;
import com.aola.lab.Model.Kind;
import com.aola.lab.Model.LoginLog;
import com.aola.lab.Model.PlatformGroup;
import com.aola.lab.Model.Post;
import com.aola.lab.Model.PostLike;
import com.aola.lab.Model.ResourceFile;
import com.aola.lab.Model.Tag;
import com.aola.lab.Model.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public class Repositories {
    public interface Groups extends JpaRepository<PlatformGroup, Long> {
        Optional<PlatformGroup> findByName(String name);
        boolean existsByName(String name);
    }

    public interface Users extends JpaRepository<User, Long> {
        Optional<User> findByUsername(String username);

        @Query(value = "select * from app_users where id = :id for update", nativeQuery = true)
        Optional<User> findByIdForUpdate(@Param("id") Long id);

        boolean existsByUsername(String username);
    }

    public interface Logs extends JpaRepository<LoginLog, Long> {
        List<LoginLog> findTop5ByUserOrderByLoggedAtDescIdDesc(User user);
    }

    public interface Friendships extends JpaRepository<Friendship, Long> {
        Optional<Friendship> findByLowUserAndHighUser(User low, User high);

        List<Friendship> findByLowUserOrHighUser(User low, User high);
    }

    public interface Tags extends JpaRepository<Tag, Long> {
        boolean existsByName(String name);
    }

    public interface Posts extends JpaRepository<Post, Long> {
        boolean existsByFileMd5(String fileMd5);

        boolean existsByFileMd5AndIdNot(String fileMd5, Long id);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select p from Post p where p.id = :id")
        Optional<Post> findByIdForUpdate(@Param("id") Long id);

        List<Post> findAllByOrderByUpdatedAtDesc();

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select p from Post p where p.kind = com.aola.lab.Model.Kind.DISCUSSION and p.recommendedPinned = true")
        List<Post> findPinnedDiscussionsForUpdate();

        List<Post> findByRecommendedPinnedTrueAndKindOrderByIdAsc(Kind kind);

        String DISCUSSION_FILTER = " where p.kind = :kind and p.group is not null"
                + " and p.review = com.aola.lab.Model.Review.APPROVED"
                + " and p.visibility = com.aola.lab.Model.Visibility.PUBLIC";
        String REPLY_TIME = "coalesce((select max(c.createdAt) from Comment c where c.post = p), p.createdAt)";

        interface DiscussionEntry {
            Post getPost();
            LocalDateTime getActivity();
        }

        @Query("select p as post, " + REPLY_TIME + " as activity from Post p" + DISCUSSION_FILTER
                + " and p.recommendedPinned = false"
                + " and (:before is null or " + REPLY_TIME + " < :before or (" + REPLY_TIME
                + " = :before and p.id < :beforeId)) order by activity desc, p.id desc")
        List<DiscussionEntry> findDiscussionFeed(@Param("kind") Kind kind, @Param("before") LocalDateTime before,
                @Param("beforeId") Long beforeId, org.springframework.data.domain.Pageable limit);

        @Query("select count(p) from Post p" + DISCUSSION_FILTER + " and p.group.id = :groupId")
        long countPublicDiscussions(@Param("kind") Kind kind, @Param("groupId") Long groupId);

        String LIBRARY_FILTER = " from Post p where p.kind <> com.aola.lab.Model.Kind.DISCUSSION"
                + " and ((:gid is null and p.group is null) or p.group.id = :gid)"
                + " and (:kind is null or p.kind = :kind)"
                + " and (:from is null or p.updatedAt >= :from) and (:until is null or p.updatedAt < :until)"
                + " and (:tag is null or exists (select t.id from p.tags t where t.id = :tag))"
                + " and (:term = '' or locate(:term, lower(p.title)) > 0 or locate(:term, lower(p.body)) > 0)"
                + " and (:admin = true or p.author.id = :viewer or"
                + " (p.review = com.aola.lab.Model.Review.APPROVED and (p.visibility = com.aola.lab.Model.Visibility.PUBLIC"
                + " or (p.visibility = com.aola.lab.Model.Visibility.FRIENDS and exists (select f.id from Friendship f"
                + " where f.status = com.aola.lab.Model.FriendshipStatus.ACCEPTED and"
                + " ((f.lowUser.id = :viewer and f.highUser = p.author) or (f.highUser.id = :viewer and f.lowUser = p.author)))))))";

        @Query(value = "select p" + LIBRARY_FILTER
                + " order by case when :sort = 'likes' then (select count(l) from PostLike l where l.post = p)"
                + " when :sort = 'views' then p.viewCount else 0 end desc, p.updatedAt desc, p.id desc",
                countQuery = "select count(p)" + LIBRARY_FILTER)
        org.springframework.data.domain.Page<Post> findLibraryPage(@Param("gid") Long groupId,
                @Param("kind") Kind kind, @Param("from") LocalDateTime from, @Param("until") LocalDateTime until,
                @Param("tag") Long tag, @Param("term") String term, @Param("admin") boolean admin,
                @Param("viewer") Long viewer, @Param("sort") String sort, org.springframework.data.domain.Pageable pageable);

        List<Post> findByAuthorAndKindOrderByUpdatedAtDesc(User user, Kind kind);

        long countByAuthorAndKind(User user, Kind kind);

        long countByAuthorAndKindAndCreatedAtGreaterThanEqual(User user, Kind kind, LocalDateTime since);

        long countByAuthorAndKindAndReviewAndCreatedAtGreaterThanEqual(User user, Kind kind,
                com.aola.lab.Model.Review review, LocalDateTime since);

        @Query("select count(p) from Post p where p.author = :user and p.kind = :kind and (p.group.id = :gid or (:gid is null and p.group is null))")
        long countByAuthorAndKindAndGroup(@Param("user") User user, @Param("kind") Kind kind, @Param("gid") Long gid);
    }

    public interface PostLikes extends JpaRepository<PostLike, Long> {
        @Modifying
        @Query("delete from PostLike l where l.post.id = :postId")
        void deleteForPost(@Param("postId") Long postId);

        boolean existsByPostAndUser(Post post, User user);

        long countByPost(Post post);

        long countByPostAuthor(User author);

        Optional<PostLike> findByPostAndUser(Post post, User user);
    }

    public interface Comments extends JpaRepository<Comment, Long> {
        @Modifying
        @Query("delete from Comment c where c.post.id = :postId and c.parent is not null")
        void deleteRepliesForPost(@Param("postId") Long postId);

        @Modifying
        @Query("delete from Comment c where c.post.id = :postId and c.parent is null")
        void deleteRootsForPost(@Param("postId") Long postId);

        List<Comment> findByPostAndParentIsNullOrderByCreatedAtDesc(Post post);

        List<Comment> findByParentOrderByCreatedAtAsc(Comment parent);

        List<Comment> findTop5ByPostAuthorOrderByCreatedAtDesc(User author);

        long countByPost(Post post);

        long countByPostAuthor(User author);
    }

    public interface ActivityScores extends JpaRepository<ActivityScore, Long> {
        Optional<ActivityScore> findByActivityKeyAndUser(String activityKey, User user);

        List<ActivityScore> findByActivityKeyOrderByTotalPointsDescUpdatedAtAscIdAsc(String activityKey);
    }

    public interface ActivityRedeemCodes extends JpaRepository<ActivityRedeemCode, Long> {
        Optional<ActivityRedeemCode> findByRedeemCode(String redeemCode);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select c from ActivityRedeemCode c where c.redeemCode = :redeemCode")
        Optional<ActivityRedeemCode> findByRedeemCodeForUpdate(@Param("redeemCode") String redeemCode);

        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select c from ActivityRedeemCode c where c.user = :user and c.redeemType = :redeemType")
        Optional<ActivityRedeemCode> findByUserAndRedeemTypeForUpdate(@Param("user") User user,
                @Param("redeemType") String redeemType);
    }

    public interface InteractionNotifications extends JpaRepository<com.aola.lab.Model.InteractionNotification, Long> {
        long countByRecipientAndReadAtIsNull(User recipient);

        long countByRecipientAndTypeAndReadAtIsNull(User recipient,
                com.aola.lab.Model.InteractionNotification.Type type);

        @org.springframework.data.jpa.repository.Query("select n from InteractionNotification n "
                + "join fetch n.actor join fetch n.post left join fetch n.comment "
                + "where n.recipient = :recipient and n.type = :type order by n.id desc")
        java.util.List<com.aola.lab.Model.InteractionNotification> findInbox(@Param("recipient") User recipient,
                @Param("type") com.aola.lab.Model.InteractionNotification.Type type,
                org.springframework.data.domain.Pageable limit);

        java.util.Optional<com.aola.lab.Model.InteractionNotification> findByIdAndRecipient(Long id, User recipient);

        @Query("select n.id from InteractionNotification n "
                + "where n.recipient = :recipient and n.type = :type and n.readAt is null order by n.id")
        List<Long> findIdsForRecipientAndType(@Param("recipient") User recipient,
                @Param("type") com.aola.lab.Model.InteractionNotification.Type type);

        @Modifying
        @Query("delete from InteractionNotification n where n.post.id = :postId")
        void deleteForPost(@Param("postId") Long postId);

        @Modifying
        @Query("delete from InteractionNotification n where n.comment.id = :commentId")
        void deleteForComment(@Param("commentId") Long commentId);
    }

    public interface Folders extends JpaRepository<Folder, Long> {
        boolean existsByName(String name);

        boolean existsByNameAndIdNot(String name, Long id);

        List<Folder> findByParentIsNullOrderByNameAsc();

        List<Folder> findByParentOrderByNameAsc(Folder parent);

        List<Folder> findByParentIsNullOrParentOrderByNameAsc(Folder parent);

        boolean existsByParent(Folder parent);
    }

    public interface Resources extends JpaRepository<ResourceFile, Long> {
        List<ResourceFile> findByVisibleTrue();

        boolean existsByFolder(Folder folder);
    }
}
