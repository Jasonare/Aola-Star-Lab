package com.aola.lab;

import com.aola.lab.Model.ActivityScore;
import com.aola.lab.Model.Comment;
import com.aola.lab.Model.Folder;
import com.aola.lab.Model.InteractionNotification;
import com.aola.lab.Model.Kind;
import com.aola.lab.Model.PlatformGroup;
import com.aola.lab.Model.Post;
import com.aola.lab.Model.ResourceFile;
import com.aola.lab.Model.Review;
import com.aola.lab.Model.Tag;
import com.aola.lab.Model.User;
import com.aola.lab.Model.Visibility;
import com.aola.lab.Repositories.Comments;
import com.aola.lab.Repositories.Folders;
import com.aola.lab.Repositories.Friendships;
import com.aola.lab.Repositories.Groups;
import com.aola.lab.Repositories.Logs;
import com.aola.lab.Repositories.PostLikes;
import com.aola.lab.Repositories.Posts;
import com.aola.lab.Repositories.Resources;
import com.aola.lab.Repositories.Tags;
import com.aola.lab.Repositories.Users;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.NoSuchElementException;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;

@Controller
public class SiteController {
    private static final Pattern BYTE_RANGE_PATTERN = Pattern.compile("bytes=(\\d*)-(\\d*)");

    private final LabService service;
    private final Users users;
    private final Logs logs;
    private final Friendships friends;
    private final Posts posts;
    private final Tags tags;
    private final Comments comments;
    private final PostLikes postLikes;
    private final Folders folders;
    private final Resources resources;
    private final Groups groups;
    private final FileStore files;
    private final NotificationService notificationService;
    private final JdbcTemplate jdbc;
    private final ChronicleController chronicle;

    public SiteController(LabService service, Users users, Logs logs, Friendships friends, Posts posts, Tags tags,
            Comments comments, PostLikes postLikes, Folders folders, Resources resources, Groups groups, FileStore files,
            JdbcTemplate jdbc, ChronicleController chronicle, NotificationService notificationService) {
        this.service = service;
        this.users = users;
        this.logs = logs;
        this.friends = friends;
        this.posts = posts;
        this.tags = tags;
        this.comments = comments;
        this.postLikes = postLikes;
        this.folders = folders;
        this.resources = resources;
        this.groups = groups;
        this.files = files;
        this.notificationService = notificationService;
        this.jdbc = jdbc;
        this.chronicle = chronicle;
    }

    private User current(Authentication auth) {
        return service.user(auth.getName());
    }

    @ModelAttribute("currentUser")
    public User currentUser(Authentication auth) {
        return auth == null || !auth.isAuthenticated() || auth.getName().equals("anonymousUser") ? null : current(auth);
    }

    @ModelAttribute("unreadNotifications")
    public long unreadNotifications(Authentication auth) {
        if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getName())) {
            return 0;
        }
        return notificationService.unreadCount(current(auth));
    }

    @ModelAttribute("allGroups")
    public List<PlatformGroup> allGroups() {
        return groups.findAll();
    }

    @ModelAttribute("currentGroup")
    public PlatformGroup currentGroup(jakarta.servlet.http.HttpSession session) {
        Long gid = session == null ? null : (Long) session.getAttribute("currentGroupId");
        if (gid != null) {
            PlatformGroup selected = groups.findById(gid).orElse(null);
            if (selected != null) {
                return selected;
            }
        }
        // Use the first available group when the session has no valid selection.
        List<PlatformGroup> all = groups.findAll();
        if (!all.isEmpty()) {
            PlatformGroup first = all.get(0);
            if (session != null) session.setAttribute("currentGroupId", first.getId());
            return first;
        }
        if (session != null) session.removeAttribute("currentGroupId");
        return null;
    }

    @PostMapping("/switch-group")
    public String switchGroup(@RequestParam Long groupId, jakarta.servlet.http.HttpSession session,
            jakarta.servlet.http.HttpServletRequest request) {
        if (groups.findById(groupId).isPresent()) {
            session.setAttribute("currentGroupId", groupId);
        }
        String referer = request.getHeader("Referer");
        return "redirect:" + (referer != null && !referer.isEmpty() ? referer : "/");
    }

    private Long currentGroupId(Model model) {
        PlatformGroup g = (PlatformGroup) model.getAttribute("currentGroup");
        return g == null ? null : g.getId();
    }

    @GetMapping("/login")
    public String login() {
        return "login";
    }

    @GetMapping("/register")
    public String register() {
        return "register";
    }

    @PostMapping("/register")
    public String register(@RequestParam String username, @RequestParam String password) {
        try {
            service.register(username, password);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new IllegalArgumentException("用户名已存在或数据不符合要求");
        }
        return "redirect:/login?registered";
    }

    @GetMapping("/profile")
    public String profile() {
        return "profile";
    }

    @PostMapping("/profile")
    public String updateProfile(Authentication auth, @RequestParam String username,
            @RequestParam(required = false) String signature, jakarta.servlet.http.HttpServletRequest request,
            HttpServletResponse response) {
        User user = current(auth);
        String oldName = user.getUsername();
        try {
            service.updateProfile(user, username, signature);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new IllegalArgumentException("用户名已存在或数据不符合要求");
        }
        if (!oldName.equals(user.getUsername())) {
            new org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler().logout(request, response, auth);
            return "redirect:/login?changed";
        }
        return "redirect:/profile?saved";
    }

    @PostMapping("/profile/password")
    public String changePassword(Authentication auth, @RequestParam String oldPassword, @RequestParam String newPassword,
            @RequestParam String confirmPassword, jakarta.servlet.http.HttpServletRequest request, HttpServletResponse response) {
        if (!newPassword.equals(confirmPassword)) {
            throw new IllegalArgumentException("两次输入的新密码不一致");
        }
        service.changePassword(current(auth), oldPassword, newPassword);
        new org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler().logout(request, response, auth);
        return "redirect:/login?changed";
    }

    @GetMapping("/")
    public String home() {
        return "redirect:/recommended";
    }

    @GetMapping("/dashboard")
    public String dashboard(Authentication auth, jakarta.servlet.http.HttpServletRequest request, Model model) {
        User user = current(auth);
        Long gid = currentGroupId(model);
        model.addAttribute("blogCount", posts.countByAuthorAndKindAndGroup(user, Kind.BLOG, gid));
        model.addAttribute("videoCount", posts.countByAuthorAndKindAndGroup(user, Kind.VIDEO, gid));
        model.addAttribute("totalViews", posts.findByAuthorAndKindOrderByUpdatedAtDesc(user, Kind.BLOG).stream()
                .mapToLong(Post::getViewCount).sum()
                + posts.findByAuthorAndKindOrderByUpdatedAtDesc(user, Kind.VIDEO).stream()
                        .mapToLong(Post::getViewCount).sum());
        model.addAttribute("totalLikes", postLikes.countByPostAuthor(user));
        model.addAttribute("recentComments", comments.findTop5ByPostAuthorOrderByCreatedAtDesc(user));
        model.addAttribute("logs", logs.findTop5ByUserOrderByLoggedAtDescIdDesc(user));
        return "dashboard";
    }

    private String postImageUrl(Post post, int index) {
        if (index < 0 || index >= post.getImageKeys().size()) {
            return "";
        }
        String key = post.getImageKeys().get(index);
        if (post.getReview() == Review.APPROVED && post.getVisibility() == Visibility.PUBLIC) {
            String directUrl = files.temporaryUrl(key, 1800).orElse(null);
            if (directUrl != null) {
                return directUrl;
            }
        }
        return "/posts/" + post.getId() + "/images/" + index;
    }

    @GetMapping("/activities")
    public String activities(@RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int perPage, Model model) {
        if (perPage != 10) {
            throw new IllegalArgumentException("活动排名每页固定显示10个用户");
        }
        List<ActivityScore> ranking = service.activityRanking("双dan活动");
        int total = ranking.size();
        int totalPages = Math.max(1, (total + perPage - 1) / perPage);
        int currentPage = Math.min(Math.max(page, 1), totalPages);
        int from = (currentPage - 1) * perPage;
        int to = Math.min(from + perPage, total);
        model.addAttribute("activityScores", ranking.subList(from, to));
        model.addAttribute("activityPage", currentPage);
        model.addAttribute("activityTotalPages", totalPages);
        model.addAttribute("activityTotalUsers", total);
        model.addAttribute("activityStartDate", LabService.ACTIVITY_START_DATE.toString());
        model.addAttribute("activityEndDate", LabService.ACTIVITY_END_DATE.toString());
        model.addAttribute("activeActivityTab", "双dan活动");
        return "activities";
    }

    @GetMapping("/api/activity/redeem-code")
    @org.springframework.web.bind.annotation.ResponseBody
    public ResponseEntity<String> issueActivityRedeemCode(@RequestParam String username,
            @RequestParam("type") String redeemType) {
        return ResponseEntity.ok(service.issueRedeemCode(username, redeemType));
    }

    @PostMapping("/activities/redeem")
    public String redeemActivityPoints(Authentication auth, @RequestParam String redeemCode,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirect) {
        try {
            service.redeemActivityPoints(current(auth), redeemCode);
            redirect.addFlashAttribute("activityRedeemSuccess", "兑换成功，积分已计入排行榜。");
        } catch (IllegalArgumentException e) {
            redirect.addFlashAttribute("activityRedeemError", e.getMessage());
        }
        return "redirect:/activities";
    }

    @GetMapping("/messages")
    public String notifications(Authentication auth, @RequestParam(required = false) String tab, Model model) {
        var requested = "like".equals(tab)
                ? InteractionNotification.Type.LIKE : InteractionNotification.Type.COMMENT;
        model.addAttribute("activeNotificationTab", requested);
        model.addAttribute("notificationItems", notificationService.inbox(current(auth), requested));
        model.addAttribute("commentUnread", notificationService.badge(current(auth), InteractionNotification.Type.COMMENT));
        model.addAttribute("likeUnread", notificationService.badge(current(auth), InteractionNotification.Type.LIKE));
        return "messages";
    }

    @org.springframework.web.bind.annotation.ResponseBody
    @PostMapping("/messages/{id}/read")
    public java.util.Map<String, Long> confirmNotification(Authentication auth, @PathVariable Long id,
            jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        User viewer = current(auth);
        long unread = notificationService.confirm(viewer, id);
        return java.util.Map.of("unread", unread,
                "commentUnread", notificationService.badge(viewer, InteractionNotification.Type.COMMENT),
                "likeUnread", notificationService.badge(viewer, InteractionNotification.Type.LIKE));
    }

    @GetMapping("/recommended")
    public String recommended(Authentication auth, @RequestParam(required = false) String cursor,
            jakarta.servlet.http.HttpServletRequest request, Model model) {
        populateFeed(cursor, model);
        User user = current(auth);
        model.addAttribute("isAdmin", user.isAdmin());
        model.addAttribute("currentUserId", user.getId());
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        if (session != null && Boolean.TRUE.equals(session.getAttribute("showLoginWelcome"))) {
            model.addAttribute("showLoginWelcome", true);
            session.removeAttribute("showLoginWelcome");
        }
        return "recommended";
    }

    private String feedCursor(Repositories.Posts.DiscussionEntry entry) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                (entry.getPost().getId() + ":" + entry.getActivity()).getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/recommended/{id}/pin")
    public String toggleRecommendedPin(Authentication auth, @PathVariable Long id) {
        service.toggleRecommendedPin(current(auth), id);
        return "redirect:/recommended";
    }

    @GetMapping("/recommended/api")
    public String recommendedBatch(Authentication auth, @RequestParam(required = false) String cursor, Model model) {
        populateFeed(cursor, model);
        User user = current(auth);
        model.addAttribute("isAdmin", user.isAdmin());
        model.addAttribute("currentUserId", user.getId());
        return "recommended :: feedCards";
    }

    private void populateFeed(String cursor, Model model) {
        LocalDateTime before = null;
        Long beforeId = null;
        if (cursor != null && !cursor.isBlank()) {
            try {
                String[] parts = new String(java.util.Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8)
                        .split(":", 2);
                beforeId = Long.valueOf(parts[0]);
                before = LocalDateTime.parse(parts[1]);
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("帖子列表游标无效");
            }
        }
        int pageSize = 5;
        List<Post> pinnedPosts = posts.findByRecommendedPinnedTrueAndKindOrderByIdAsc(Kind.DISCUSSION).stream()
                .filter(post -> post.getReview() == Review.APPROVED && post.getVisibility() == Visibility.PUBLIC
                        && post.getGroup() != null)
                .toList();
        boolean firstBatch = before == null;
        List<Repositories.Posts.DiscussionEntry> entries = posts.findDiscussionFeed(Kind.DISCUSSION, before,
                beforeId, org.springframework.data.domain.PageRequest.of(0, pageSize + 1));
        List<Post> feed = new ArrayList<>();
        if (firstBatch) {
            pinnedPosts.forEach(feed::add);
        }
        List<Repositories.Posts.DiscussionEntry> selectedEntries = entries.stream().limit(pageSize + 1L).toList();
        selectedEntries.stream().limit(pageSize).map(Repositories.Posts.DiscussionEntry::getPost).forEach(feed::add);
        boolean hasMore = selectedEntries.size() > pageSize;
        Repositories.Posts.DiscussionEntry lastEntry = selectedEntries.isEmpty() ? null
                : selectedEntries.get(Math.min(pageSize, selectedEntries.size()) - 1);
        model.addAttribute("feedPosts", feed);
        var feedImageUrls = new java.util.HashMap<Long, String>();
        for (Post post : feed) {
            if (!post.getImageKeys().isEmpty()) {
                feedImageUrls.put(post.getId(), postImageUrl(post, 0));
            }
        }
        model.addAttribute("feedImageUrls", feedImageUrls);
        model.addAttribute("feedActivity", java.util.stream.Stream.concat(
                entries.stream(), posts.findByRecommendedPinnedTrueAndKindOrderByIdAsc(Kind.DISCUSSION).stream()
                        .map(post -> new Repositories.Posts.DiscussionEntry() {
                            @Override
                            public Post getPost() { return post; }
                            @Override
                            public LocalDateTime getActivity() { return post.getCreatedAt(); }
                        }))
                .collect(java.util.stream.Collectors.toMap(entry -> entry.getPost().getId(),
                        Repositories.Posts.DiscussionEntry::getActivity, (first, second) -> first)));
        model.addAttribute("feedSummaries", feed.stream().collect(java.util.stream.Collectors.toMap(Post::getId, post -> {
            String body = post.getBody() == null ? "" : post.getBody().strip().replaceAll("\\s+", " ");
            return body.codePointCount(0, body.length()) > 50
                    ? body.substring(0, body.offsetByCodePoints(0, 50)) + "…" : body;
        })));
        model.addAttribute("feedLikeCounts", feed.stream().collect(java.util.stream.Collectors.toMap(Post::getId,
                postLikes::countByPost)));
        model.addAttribute("feedCommentCounts", feed.stream().collect(java.util.stream.Collectors.toMap(Post::getId,
                comments::countByPost)));
        model.addAttribute("feedGroupCounts", feed.stream().collect(java.util.stream.Collectors.toMap(Post::getId,
                post -> posts.countPublicDiscussions(Kind.DISCUSSION, post.getGroup().getId()))));
        model.addAttribute("nextCursor", hasMore && lastEntry != null ? feedCursor(lastEntry) : "");
        model.addAttribute("feedHasMore", hasMore);
    }

    @GetMapping("/chronicle")
    public String chronicle() {
        return "chronicle";
    }

    @GetMapping("/chronicle/year")
    public String chronicleYear(@RequestParam String year, Model model) {
        ChronicleController.Snapshot snapshot = chronicle.get();
        List<ChronicleYearEntry> entries = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode node : snapshot.nodes()) {
            if (node.path("year").asText().equals(year)) {
                entries.add(new ChronicleYearEntry(node.path("title").asText(), node.path("yabi").asText(),
                        node.path("description").asText(), node.path("detail").asText()));
            }
        }
        if (entries.isEmpty()) {
            throw new NoSuchElementException("该年份没有编年史节点。");
        }
        model.addAttribute("chronicleYear", year);
        model.addAttribute("chronicleEntries", entries);
        return "chronicle-year";
    }

    public record ChronicleYearEntry(String title, String yabi, String description, String detail) {
    }

    @GetMapping("/works")
    public String works(Authentication auth, @RequestParam(defaultValue = "BLOG") Kind kind, Model model) {
        User user = current(auth);
        List<Post> userWorks = posts.findByAuthorAndKindOrderByUpdatedAtDesc(user, kind);
        model.addAttribute("works", userWorks);
        model.addAttribute("postDates", userWorks.stream().collect(java.util.stream.Collectors.toMap(
                Post::getId, this::postDateLabel)));
        model.addAttribute("likeCounts", userWorks.stream().collect(java.util.stream.Collectors.toMap(
                Post::getId, postLikes::countByPost)));
        model.addAttribute("commentCounts", userWorks.stream().collect(java.util.stream.Collectors.toMap(
                Post::getId, comments::countByPost)));
        model.addAttribute("selectedKind", kind);
        return "works";
    }

    @GetMapping("/friends")
    public String friends(Authentication auth, Model model) {
        User user = current(auth);
        model.addAttribute("friendships", friends.findByLowUserOrHighUser(user, user));
        return "friends";
    }

    @PostMapping("/friends/request")
    public String friendRequest(Authentication auth, @RequestParam String username) {
        service.requestFriend(current(auth), username);
        return "redirect:/friends";
    }

    @PostMapping("/friends/{id}/accept")
    public String friendAccept(Authentication auth, @PathVariable Long id) {
        service.acceptFriend(current(auth), id);
        return "redirect:/friends";
    }

    private String postDateLabel(Post post) {
        boolean updated = post.getUpdatedAt() != null && post.getCreatedAt() != null
                && post.getUpdatedAt().isAfter(post.getCreatedAt());
        LocalDateTime displayTime = updated ? post.getUpdatedAt() : post.getCreatedAt();
        return (updated ? "更新于 " : "发布于 ")
                + java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(displayTime);
    }

    @GetMapping("/posts")
    public String posts(Authentication auth, @RequestParam(required = false) String q,
            @RequestParam(required = false) Long tag, @RequestParam(required = false) Kind kind,
            @RequestParam(defaultValue = "time") String sort,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate until,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer perPage, Model model) {
        if (from != null && until != null && from.isAfter(until)) {
            throw new IllegalArgumentException("起始时间不能晚于终止时间");
        }
        User user = current(auth);
        String query = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        LocalDateTime fromTime = from == null ? null : from.atStartOfDay();
        LocalDateTime untilTime = until == null ? null : until.plusDays(1).atStartOfDay();
        int pageSize = perPage == null ? 10 : perPage;
        if (pageSize != 5 && pageSize != 10 && pageSize != 20) {
            throw new IllegalArgumentException("每页数量仅支持 5、10 或 20");
        }
        int requestedPage = Math.max(0, page == null ? 0 : page - 1);
        org.springframework.data.domain.Page<Post> result = posts.findLibraryPage(currentGroupId(model), kind,
                fromTime, untilTime, tag, query, user.isAdmin(), user.getId(),
                List.of("time", "likes", "views").contains(sort) ? sort : "time",
                org.springframework.data.domain.PageRequest.of(requestedPage, pageSize));
        List<Post> visiblePosts = result.getContent();
        model.addAttribute("pageNumber", result.getNumber() + 1);
        model.addAttribute("pageSize", pageSize);
        model.addAttribute("totalPages", result.getTotalPages());
        model.addAttribute("totalResults", result.getTotalElements());
        model.addAttribute("pageSizes", List.of(5, 10, 20));
        model.addAttribute("posts", visiblePosts);
        model.addAttribute("postDates", visiblePosts.stream().collect(java.util.stream.Collectors.toMap(
                Post::getId, this::postDateLabel)));
        model.addAttribute("likeCounts", visiblePosts.stream().collect(java.util.stream.Collectors.toMap(
                Post::getId, postLikes::countByPost)));
        model.addAttribute("commentCounts", visiblePosts.stream().collect(java.util.stream.Collectors.toMap(
                Post::getId, comments::countByPost)));
        model.addAttribute("tags", tags.findAll());
        model.addAttribute("query", q);
        model.addAttribute("selectedTag", tag);
        model.addAttribute("selectedKind", kind);
        model.addAttribute("selectedSort", sort);
        model.addAttribute("fromDate", from);
        model.addAttribute("untilDate", until);
        model.addAttribute("sectionTitle", kind == Kind.VIDEO ? "视频专区" : kind == Kind.BLOG ? "文章专区" : "内容库");
        return "posts";
    }

    @GetMapping("/posts/new")
    public String newPost(@RequestParam(defaultValue = "BLOG") Kind kind, Model model) {
        Post post = new Post();
        post.setKind(kind);
        if (kind == Kind.DISCUSSION) {
            post.setGroup((PlatformGroup) model.getAttribute("currentGroup"));
        }
        post.setVisibility(Visibility.PUBLIC);
        model.addAttribute("post", post);
        model.addAttribute("selectedTagIds", List.of());
        model.addAttribute("tags", tags.findAll());
        return kind == Kind.DISCUSSION ? "discussion-form" : "post-form";
    }

    @GetMapping("/posts/{id}/edit")
    public String edit(Authentication auth, @PathVariable Long id, Model model) {
        Post post = service.ownedPost(current(auth), id);
        model.addAttribute("post", post);
        model.addAttribute("selectedTagIds", post.getTags().stream().map(Tag::getId).toList());
        model.addAttribute("tags", tags.findAll());
        return "post-form";
    }

    @PostMapping("/posts/save")
    public String save(Authentication auth, Model model,
            @RequestParam(required = false) Long id, @RequestParam Kind kind,
            @RequestParam String title, @RequestParam(required = false) String body,
            @RequestParam Visibility visibility, @RequestParam(required = false) List<Long> tagIds,
            @RequestParam(required = false, defaultValue = "false") boolean imageSelectionProvided,
            @RequestParam(required = false) List<Integer> retainedImageIndexes,
            @RequestParam(required = false, defaultValue = "false") boolean imageOrderProvided,
            @RequestParam(required = false) List<String> imageOrder,
            @RequestParam(required = false) MultipartFile cover,
            @RequestParam(required = false) List<MultipartFile> files,
            @RequestParam(required = false) Long groupId)
            throws IOException {
        User user = current(auth);
        if (kind == null) {
            throw new IllegalArgumentException("内容类型无效");
        }
        Post post = id == null ? new Post() : service.ownedPost(user, id);
        if (id != null && post.getKind() != kind) {
            throw new IllegalArgumentException("内容类型无效");
        }
        if (kind == Kind.DISCUSSION) {
            if (groupId == null || body == null || body.isBlank()) {
                throw new IllegalArgumentException("请选择群组并填写帖子正文");
            }
            post.setGroup(groups.findById(groupId).orElseThrow());
            visibility = Visibility.PUBLIC;
        } else {
            PlatformGroup selectedGroup = (PlatformGroup) model.getAttribute("currentGroup");
            if (selectedGroup == null) {
                throw new IllegalArgumentException("当前没有可用群组，无法发布内容");
            }
            post.setGroup(selectedGroup);
        }
        boolean hasCover = cover != null && !cover.isEmpty();
        if (hasCover && kind != Kind.VIDEO) {
            throw new IllegalArgumentException("只有视频可以上传封面");
        }
        List<String> removedFileKeys = new ArrayList<>();
        List<FileStore.Stored> uploaded = new ArrayList<>();
        boolean coverGenerationFailed = false;
        try {
            List<MultipartFile> incoming = files == null ? List.of() : files.stream().filter(file -> !file.isEmpty()).toList();
            if (kind == Kind.DISCUSSION) {
                if (incoming.size() > 9) throw new IllegalArgumentException("帖子最多上传9张图片");
                List<String> keys = new ArrayList<>();
                List<String> types = new ArrayList<>();
                for (MultipartFile file : incoming) {
                    if (file.getContentType() == null || !file.getContentType().startsWith("image/")) {
                        throw new IllegalArgumentException("帖子仅支持上传图片");
                    }
                    FileStore.Stored saved = this.files.save(file, "image");
                    uploaded.add(saved);
                    keys.add(saved.key());
                    types.add(saved.type());
                }
                post.setOrderedImageLists(keys, types);
                post.setFileKey(null);
                post.setFileType(null);
            } else if (kind == Kind.BLOG) {
                List<String> originalKeys = new ArrayList<>(post.getImageKeys());
                List<String> originalTypes = new ArrayList<>(post.getImageTypes());
                List<String> order = new ArrayList<>();
                if (imageOrderProvided) {
                    if (imageOrder != null) order.addAll(imageOrder);
                } else {
                    List<Integer> retained = !imageSelectionProvided
                            ? java.util.stream.IntStream.range(0, originalKeys.size()).boxed().toList()
                            : retainedImageIndexes == null ? List.of()
                                    : retainedImageIndexes.stream().distinct().filter(index -> index >= 0 && index < originalKeys.size()).sorted().toList();
                    retained.forEach(index -> order.add("old:" + index));
                    for (int i = 0; i < incoming.size(); i++) order.add("new:" + i);
                }
                if (order.size() > 9) throw new IllegalArgumentException("文章最多保留或上传9张图片");
                java.util.Set<Integer> oldIndexes = new java.util.HashSet<>();
                java.util.Set<Integer> newIndexes = new java.util.HashSet<>();
                for (String item : order) {
                    if (item == null || !item.matches("(old|new):[0-9]{1,3}")) throw new IllegalArgumentException("图片顺序无效");
                    boolean old = item.startsWith("old:");
                    int index = Integer.parseInt(item.substring(4));
                    if (index >= (old ? originalKeys.size() : incoming.size())
                            || !(old ? oldIndexes : newIndexes).add(index)) throw new IllegalArgumentException("图片顺序无效");
                }
                if (newIndexes.size() != incoming.size()) throw new IllegalArgumentException("图片顺序无效");
                for (MultipartFile file : incoming) {
                    if (file.getContentType() == null || !file.getContentType().startsWith("image/")) {
                        throw new IllegalArgumentException("文章仅支持上传图片");
                    }
                    uploaded.add(this.files.save(file, "image"));
                }
                List<String> keys = new ArrayList<>();
                List<String> types = new ArrayList<>();
                for (String item : order) {
                    int index = Integer.parseInt(item.substring(4));
                    if (item.startsWith("old:")) {
                        keys.add(originalKeys.get(index));
                        types.add(index < originalTypes.size() ? originalTypes.get(index) : "image/jpeg");
                    } else {
                        keys.add(uploaded.get(index).key());
                        types.add(uploaded.get(index).type());
                    }
                }
                for (int i = 0; i < originalKeys.size(); i++) {
                    if (!oldIndexes.contains(i)) removedFileKeys.add(originalKeys.get(i));
                }
                post.setOrderedImageLists(keys, types);
                post.setFileKey(null);
                post.setFileType(null);
            } else if (incoming.size() > 1) {
                throw new IllegalArgumentException("视频只能上传一个MP4文件");
            } else if (!incoming.isEmpty()) {
                MultipartFile file = incoming.get(0);
                String videoMd5 = this.files.md5(file);
                if (service.videoMd5Exists(videoMd5)) {
                    throw new IllegalArgumentException("该视频已经上传过，请不要重复上传！");
                }
                FileStore.Stored saved = this.files.save(file, "video");
                uploaded.add(saved);
                if (post.getFileKey() != null) {
                    removedFileKeys.add(post.getFileKey());
                }
                post.setFileKey(saved.key());
                post.setFileType(saved.type());
                post.setFileMd5(videoMd5);
            }
            if (kind == Kind.VIDEO) {
                FileStore.Stored savedCover = null;
                if (hasCover) {
                    savedCover = this.files.save(cover, "cover");
                } else if (post.getFileKey() != null && (!incoming.isEmpty() || post.getCoverKey() == null)) {
                    savedCover = this.files.createVideoCover(post.getFileKey()).orElse(null);
                    coverGenerationFailed = savedCover == null;
                }
                if (savedCover != null) {
                    uploaded.add(savedCover);
                    if (post.getCoverKey() != null) {
                        removedFileKeys.add(post.getCoverKey());
                    }
                    post.setCoverKey(savedCover.key());
                    post.setCoverType(savedCover.type());
                }
            }
            service.savePost(post, user, kind, title, body, visibility, tagIds);
        } catch (RuntimeException | IOException e) {
            for (FileStore.Stored file : uploaded) {
                try {
                    this.files.delete(file.key());
                } catch (RuntimeException | IOException cleanupError) {
                    e.addSuppressed(cleanupError);
                }
            }
            if (kind == Kind.VIDEO && e instanceof org.springframework.dao.DataIntegrityViolationException) {
                throw new IllegalArgumentException("该视频已经上传过，请不要重复上传！", e);
            }
            throw e;
        }
        for (String removedFileKey : new java.util.LinkedHashSet<>(removedFileKeys)) {
            try {
                this.files.delete(removedFileKey);
            } catch (RuntimeException | IOException e) {
                org.slf4j.LoggerFactory.getLogger(SiteController.class)
                        .warn("清理已替换的媒体文件失败: {}", removedFileKey, e);
            }
        }
        String returnPath = switch (kind) {
            case DISCUSSION -> "/recommended?published";
            case VIDEO -> "/posts?kind=VIDEO&published";
            case BLOG -> "/posts?kind=BLOG&published";
        };
        return "redirect:" + returnPath + (coverGenerationFailed ? "&coverWarning" : "");
    }

    @GetMapping("/posts/{id}")
    public String detail(Authentication auth, @PathVariable Long id, Model model) {
        Post post = service.visiblePost(current(auth), id);
        User viewer = current(auth);
        service.incrementView(post, viewer);
        model.addAttribute("post", post);
        List<String> imageUrls = new ArrayList<>();
        for (int index = 0; index < post.getImageKeys().size(); index++) {
            imageUrls.add(postImageUrl(post, index));
        }
        model.addAttribute("imageUrls", imageUrls);
        model.addAttribute("postDateLabel", postDateLabel(post));
        model.addAttribute("likeCount", postLikes.countByPost(post));
        model.addAttribute("commentCount", comments.countByPost(post));
        model.addAttribute("liked", postLikes.existsByPostAndUser(post, viewer));
        List<Comment> topLevelComments = comments.findByPostAndParentIsNullOrderByCreatedAtDesc(post);
        for (Comment comment : topLevelComments) {
            comment.setReplies(comments.findByParentOrderByCreatedAtAsc(comment));
        }
        model.addAttribute("comments", topLevelComments);
        return "post-detail";
    }

    @PostMapping("/posts/{id}/like")
    public String like(Authentication auth, @PathVariable Long id) {
        service.toggleLike(current(auth), id);
        return "redirect:/posts/" + id;
    }

    @PostMapping("/posts/{id}/comments")
    public String comment(Authentication auth, @PathVariable Long id, @RequestParam(required = false) Long parentId,
            @RequestParam String body) {
        service.comment(current(auth), id, parentId, body);
        return "redirect:/posts/" + id;
    }

    @PostMapping(value = "/posts/{id}/like", headers = "X-Post-Interaction=fragment", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> likeAsync(Authentication auth, @PathVariable Long id) {
        User user = current(auth);
        Post post = service.visiblePost(user, id);
        boolean liked = service.toggleLike(user, id);
        return ResponseEntity.ok(java.util.Map.of("liked", liked, "likeCount", postLikes.countByPost(post)));
    }

    @PostMapping(value = "/posts/{id}/comments", headers = "X-Post-Interaction=fragment", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> commentAsync(Authentication auth, @PathVariable Long id,
            @RequestParam(required = false) Long parentId, @RequestParam String body) {
        User user = current(auth);
        Post post = service.visiblePost(user, id);
        Comment comment = service.comment(user, id, parentId, body);
        return ResponseEntity.ok(java.util.Map.of("id", comment.getId(), "parentId", parentId == null ? 0L : parentId,
                "author", user.getUsername(), "body", comment.getBody(), "createdAt", comment.getCreatedAt().toString(),
                "commentCount", comments.countByPost(post)));
    }

    @PostMapping("/posts/{id}/delete")
    public String deletePost(Authentication auth, @PathVariable Long id) {
        Kind kind = service.deletePost(current(auth), id);
        return "redirect:/works?kind=" + kind.name();
    }

    @RequestMapping(path = "/posts/{id}/file", method = {RequestMethod.GET, RequestMethod.HEAD})
    public ResponseEntity<Resource> postFile(Authentication auth, @PathVariable Long id,
            @RequestHeader(value = HttpHeaders.RANGE, required = false) String rangeHeader,
            HttpServletRequest request) {
        Post post = service.visiblePost(current(auth), id);
        if (post.getFileKey() == null) {
            throw new IllegalArgumentException("文件不存在");
        }
        Resource file = files.load(post.getFileKey());
        long length;
        try {
            length = file.contentLength();
        } catch (IOException e) {
            throw new IllegalArgumentException("文件不存在", e);
        }
        String fileType = post.getFileType();
        if ("HEAD".equals(request.getMethod()) || !"video/mp4".equalsIgnoreCase(fileType) || rangeHeader == null) {
            ResponseEntity.BodyBuilder response = ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                    .header(HttpHeaders.CONTENT_LENGTH, Long.toString(length))
                    .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                    .contentType(MediaType.parseMediaType(fileType));
            return "HEAD".equals(request.getMethod()) ? response.build() : response.body(file);
        }
        Matcher matcher = BYTE_RANGE_PATTERN.matcher(rangeHeader.trim());
        if (!matcher.matches() || rangeHeader.contains(",")) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + length)
                    .build();
        }
        long start;
        long end;
        try {
            String requestedStart = matcher.group(1);
            String requestedEnd = matcher.group(2);
            if (requestedStart.isEmpty() && requestedEnd.isEmpty()) {
                throw new NumberFormatException("Empty byte range");
            }
            if (requestedStart.isEmpty()) {
                long suffixLength = Long.parseLong(requestedEnd);
                if (suffixLength <= 0) {
                    throw new NumberFormatException("Invalid suffix range");
                }
                start = Math.max(0, length - suffixLength);
                end = length - 1;
            } else {
                start = Long.parseLong(requestedStart);
                end = requestedEnd.isEmpty() ? length - 1 : Long.parseLong(requestedEnd);
            }
        } catch (NumberFormatException e) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + length)
                    .build();
        }
        if (length == 0 || start >= length || start > end) {
            return ResponseEntity.status(org.springframework.http.HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    .header(HttpHeaders.CONTENT_RANGE, "bytes */" + length)
                    .build();
        }
        end = Math.min(end, length - 1);
        Resource range = files.range(file, start, end);
        return ResponseEntity.status(org.springframework.http.HttpStatus.PARTIAL_CONTENT)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.ACCEPT_RANGES, "bytes")
                .header(HttpHeaders.CONTENT_RANGE, "bytes " + start + "-" + end + "/" + length)
                .header(HttpHeaders.CONTENT_LENGTH, Long.toString(end - start + 1))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .contentType(MediaType.parseMediaType(fileType))
                .body(range);
    }

    @GetMapping("/posts/{id}/cover")
    public ResponseEntity<Resource> postCover(Authentication auth, @PathVariable Long id) {
        Post post = service.visiblePost(current(auth), id);
        if (post.getKind() != Kind.VIDEO) {
            throw new IllegalArgumentException("视频封面不存在");
        }
        if (post.getCoverKey() == null || post.getCoverType() == null) {
            throw new IllegalArgumentException("视频封面不存在");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .contentType(MediaType.parseMediaType(post.getCoverType()))
                .body(files.load(post.getCoverKey()));
    }

    @GetMapping("/posts/{id}/images/{index}")
    public ResponseEntity<Resource> postImage(Authentication auth, @PathVariable Long id, @PathVariable int index) {
        Post post = service.visiblePost(current(auth), id);
        if (index < 0 || index >= post.getImageKeys().size()) {
            throw new IllegalArgumentException("图片不存在");
        }
        String key = post.getImageKeys().get(index);
        if (post.getReview() == Review.APPROVED && post.getVisibility() == Visibility.PUBLIC) {
            var directUrl = files.temporaryUrl(key, 1800);
            if (directUrl.isPresent()) {
                return ResponseEntity.status(HttpStatus.FOUND)
                        .location(java.net.URI.create(directUrl.get()))
                        .cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePrivate())
                        .varyBy(HttpHeaders.COOKIE)
                        .build();
            }
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .contentType(MediaType.parseMediaType(index < post.getImageTypes().size() ? post.getImageTypes().get(index) : "image/jpeg"))
                .body(files.load(key));
    }

    @GetMapping("/resources")
    public String resources(Authentication auth, @RequestParam(required = false) Long folderId, Model model) {
        User user = current(auth);
        Folder activeFolder = folderId == null ? null : folders.findById(folderId).orElseThrow();
        List<ResourceFile> available = user.isAdmin() ? resources.findAll() : resources.findByVisibleTrue();
        model.addAttribute("items", activeFolder == null ? List.of() : available.stream()
                .filter(item -> item.getFolder().getId().equals(activeFolder.getId()))
                .toList());
        model.addAttribute("foldersForUpload", folders.findAll());
        model.addAttribute("folders", activeFolder == null ? folders.findByParentIsNullOrderByNameAsc()
                : folders.findByParentOrderByNameAsc(activeFolder));
        model.addAttribute("activeFolder", activeFolder);
        model.addAttribute("parentFolder", activeFolder == null ? null : activeFolder.getParent());
        return "resources";
    }

    @GetMapping("/resources/{id}/file")
    public ResponseEntity<Resource> resourceFile(Authentication auth, @PathVariable Long id) {
        ResourceFile resource = resources.findById(id).orElseThrow();
        if (!resource.isVisible() && !current(auth).isAdmin()) {
            throw new AccessDeniedException("无权访问");
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(resource.getName(), StandardCharsets.UTF_8)
                                .build().toString())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(files.load(resource.getFileKey()));
    }

    @GetMapping("/admin")
    public String admin(@RequestParam(required = false) String tagQuery, Model model) {
        List<Post> pending = posts.findAllByOrderByUpdatedAtDesc().stream()
                .filter(post -> post.getReview() == Review.PENDING).toList();
        model.addAttribute("pending", pending);
        model.addAttribute("pendingBlogs", pending.stream().filter(post -> post.getKind() == Kind.BLOG).toList());
        model.addAttribute("pendingVideos", pending.stream().filter(post -> post.getKind() == Kind.VIDEO).toList());
        model.addAttribute("pendingDiscussions", pending.stream().filter(post -> post.getKind() == Kind.DISCUSSION).toList());
        String normalizedTagQuery = tagQuery == null ? "" : tagQuery.trim().toLowerCase(Locale.ROOT);
        model.addAttribute("tags", tags.findAll().stream()
                .filter(tag -> normalizedTagQuery.isEmpty() || tag.getName().toLowerCase(Locale.ROOT).contains(normalizedTagQuery)).toList());
        model.addAttribute("tagQuery", tagQuery);
        model.addAttribute("folders", folders.findByParentIsNullOrderByNameAsc());
        model.addAttribute("allFolders", folders.findAll());
        model.addAttribute("foldersForUpload", folders.findAll());
        model.addAttribute("adminGroups", groups.findAll());
        return "admin";
    }

    @PostMapping("/admin/review/{id}")
    public String review(@PathVariable Long id, @RequestParam boolean approve,
            @RequestParam(required = false) String reason) {
        service.review(id, approve, reason);
        return "redirect:/admin";
    }

    @PostMapping("/admin/tags")
    public String addTag(@RequestParam String name) {
        name = name.trim();
        if (name.isEmpty() || name.length() > 40 || tags.existsByName(name)) {
            throw new IllegalArgumentException("标签无效或已存在");
        }
        Tag tag = new Tag();
        tag.setName(name);
        tags.save(tag);
        return "redirect:/admin";
    }

    @PostMapping("/admin/tags/{id}")
    public String editTag(@PathVariable Long id, @RequestParam String name) {
        Tag tag = tags.findById(id).orElseThrow();
        name = name.trim();
        if (name.isEmpty() || name.length() > 40 || (tags.existsByName(name) && !tag.getName().equals(name))) {
            throw new IllegalArgumentException("标签名称无效或已存在");
        }
        tag.setName(name);
        tags.save(tag);
        return "redirect:/admin";
    }

    @Transactional
    @PostMapping("/admin/tags/{id}/delete")
    public String deleteTag(@PathVariable Long id) {
        Tag tag = tags.findById(id).orElseThrow();
        for (Post post : posts.findAll()) {
            if (post.getTags().removeIf(item -> item.getId().equals(id))) {
                posts.save(post);
            }
        }
        tags.delete(tag);
        return "redirect:/admin";
    }

    @PostMapping("/admin/folders")
    public String folder(@RequestParam String name, @RequestParam(required = false) Long parentId) {
        name = name.trim();
        if (name.isEmpty() || name.length() > 100 || folders.existsByName(name)) {
            throw new IllegalArgumentException("目录名称无效或已存在");
        }
        Folder folder = new Folder();
        folder.setName(name);
        if (parentId != null) {
            folder.setParent(folders.findById(parentId).orElseThrow());
        }
        folders.save(folder);
        return "redirect:/admin";
    }

    @PostMapping("/admin/folders/{id}/edit")
    public String editFolder(@PathVariable Long id, @RequestParam String name) {
        Folder folder = folders.findById(id).orElseThrow();
        name = name.trim();
        if (name.isEmpty() || name.length() > 100 || folders.existsByNameAndIdNot(name, id)) {
            throw new IllegalArgumentException("目录名称无效或已存在");
        }
        folder.setName(name);
        folders.save(folder);
        return "redirect:/admin";
    }

    @Transactional
    @PostMapping("/admin/folders/{id}/delete")
    public String deleteFolder(@PathVariable Long id) {
        Folder folder = folders.findById(id).orElseThrow();
        if (folders.existsByParent(folder) || resources.existsByFolder(folder)) {
            throw new IllegalArgumentException("该目录包含子目录或资源，请先移除内容");
        }
        folders.delete(folder);
        return "redirect:/admin";
    }

    @PostMapping("/admin/resources")
    public String resource(@RequestParam Long folderId, @RequestParam MultipartFile file) throws IOException {
        Folder folder = folders.findById(folderId).orElseThrow();
        FileStore.Stored saved = files.save(file, "resource");
        try {
            ResourceFile resource = new ResourceFile();
            resource.setFolder(folder);
            resource.setName(file.getOriginalFilename());
            resource.setFileKey(saved.key());
            resource.setFileType(saved.type());
            resource.setVisible(true);
            resources.save(resource);
        } catch (RuntimeException e) {
            files.delete(saved.key());
            throw e;
        }
        return "redirect:/admin?tab=folders-tab";
    }

    @PostMapping("/admin/resources/{id}/visibility")
    public String resourceVisibility(@PathVariable Long id) {
        ResourceFile resource = resources.findById(id).orElseThrow();
        resource.setVisible(!resource.isVisible());
        resources.save(resource);
        return "redirect:/resources";
    }

    /* ---- Group management ---- */
    @PostMapping("/admin/groups")
    public String addGroup(@RequestParam String name, @RequestParam(required = false) String description) {
        name = name.trim();
        if (name.isEmpty() || name.length() > 50 || groups.existsByName(name)) {
            throw new IllegalArgumentException("群组名称无效或已存在");
        }
        PlatformGroup group = new PlatformGroup();
        group.setName(name);
        group.setDescription(description == null || description.isBlank() ? null : description.trim());
        groups.save(group);
        return "redirect:/admin?tab=groups-tab";
    }

    @PostMapping("/admin/groups/{id}/edit")
    public String editGroup(@PathVariable Long id, @RequestParam String name,
            @RequestParam(required = false) String description,
            @RequestParam(required = false) MultipartFile avatar,
            org.springframework.web.servlet.mvc.support.RedirectAttributes redirect) throws IOException {
        PlatformGroup group = groups.findById(id).orElse(null);
        if (group == null) {
            redirect.addFlashAttribute("groupEditError", "该群组已不存在，请刷新后重试。");
            return "redirect:/admin?tab=groups-tab";
        }
        name = name.trim();
        String cleanDescription = description == null || description.isBlank() ? null : description.trim();
        if (name.isEmpty() || name.length() > 50
                || (cleanDescription != null && cleanDescription.length() > 200)
                || (groups.existsByName(name) && !group.getName().equals(name))) {
            redirect.addFlashAttribute("groupEditError", "群组名称需为 1–50 字、简介不超过 200 字，且名称不能重复。已保留原设置，请修改后重试。");
            return "redirect:/admin?tab=groups-tab";
        }
        group.setName(name);
        group.setDescription(cleanDescription);
        FileStore.Stored avatarFile = null;
        if (avatar != null && !avatar.isEmpty()) {
            avatarFile = files.save(avatar, "group-avatar");
            group.setAvatarKey(avatarFile.key());
            group.setAvatarType(avatarFile.type());
        }
        groups.save(group);
        redirect.addFlashAttribute("groupEditSuccess", "群组信息已更新。");
        return "redirect:/admin?tab=groups-tab";
    }

    @GetMapping("/groups/{id}/avatar")
    public ResponseEntity<Resource> groupAvatar(@PathVariable Long id) {
        PlatformGroup group = groups.findById(id).orElseThrow();
        if (group.getAvatarKey() == null || group.getAvatarType() == null
                || !group.getAvatarType().matches("image/(png|jpeg|webp)")) {
            throw new NoSuchElementException("群组头像不存在");
        }
        CacheControl avatarCache = CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePrivate();
        var directUrl = files.temporaryUrl(group.getAvatarKey(), 1800);
        if (directUrl.isPresent()) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(java.net.URI.create(directUrl.get()))
                    .cacheControl(avatarCache)
                    .varyBy(HttpHeaders.COOKIE)
                    .build();
        }
        return ResponseEntity.ok()
                .cacheControl(avatarCache)
                .varyBy(HttpHeaders.COOKIE)
                .header("X-Content-Type-Options", "nosniff")
                .contentType(MediaType.parseMediaType(group.getAvatarType()))
                .body(files.load(group.getAvatarKey()));
    }

    @Transactional
    @PostMapping("/admin/groups/{id}/delete")
    public String deleteGroup(@PathVariable Long id) {
        PlatformGroup group = groups.findById(id).orElseThrow();
        // Unbind content before deleting
        jdbc.update("UPDATE posts SET group_id = NULL WHERE group_id = ?", id);
        jdbc.update("UPDATE resources SET group_id = NULL WHERE group_id = ?", id);
        groups.delete(group);
        return "redirect:/admin?tab=groups-tab";
    }

    @org.springframework.web.bind.annotation.ResponseBody
    @PostMapping("/messages/read-all")
    public java.util.Map<String, Object> confirmAllNotifications(Authentication auth,
            @RequestParam(defaultValue = "comment") String tab, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        User viewer = current(auth);
        var type = "like".equals(tab)
                ? InteractionNotification.Type.LIKE : InteractionNotification.Type.COMMENT;
        long unread = notificationService.confirmAll(viewer, type);
        return java.util.Map.of("unread", unread,
                "commentUnread", notificationService.badge(viewer, InteractionNotification.Type.COMMENT),
                "likeUnread", notificationService.badge(viewer, InteractionNotification.Type.LIKE));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public String badRequest(IllegalArgumentException e, Model model, HttpServletResponse response) {
        response.setStatus(400);
        model.addAttribute("message", e.getMessage());
        return "problem";
    }

    @ExceptionHandler(NoSuchElementException.class)
    public String notFound(Model model, HttpServletResponse response) {
        response.setStatus(404);
        model.addAttribute("message", "请求的内容不存在。");
        return "problem";
    }
}
