package com.aola.lab;

import com.aola.lab.Model.Folder;
import com.aola.lab.Model.Friendship;
import com.aola.lab.Model.Kind;
import com.aola.lab.Model.Post;
import com.aola.lab.Model.PlatformGroup;
import com.aola.lab.Model.PostLike;
import com.aola.lab.Model.ResourceFile;
import com.aola.lab.Model.Review;
import com.aola.lab.Model.Tag;
import com.aola.lab.Model.User;
import com.aola.lab.Model.Visibility;
import com.aola.lab.Repositories.Folders;
import com.aola.lab.Repositories.Friendships;
import com.aola.lab.Repositories.Posts;
import com.aola.lab.Repositories.Resources;
import com.aola.lab.Repositories.Tags;
import com.aola.lab.Repositories.Users;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:tests;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "app.cos.enabled=false",
        "app.cos.image-required=false",
        "app.storage=./target/test-uploads",
        "app.video-storage=./target/test-videos",
        "app.bot.enabled=false"
})
@AutoConfigureMockMvc
@Transactional
class ApplicationTest {
    @Autowired
    MockMvc mvc;
    @Autowired
    LabService service;
    @Autowired
    Users users;
    @Autowired
    Posts posts;
    @Autowired
    Friendships friendships;
    @Autowired
    Resources resources;
    @Autowired
    Tags tags;
    @Autowired
    Repositories.PostLikes postLikes;
    @Autowired
    Folders folders;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    FileStore files;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    java.time.Clock clock;
    @Autowired
    Repositories.Groups groups;
    @Autowired
    BotContentService botContentService;
    @Autowired
    BotProperties botProperties;
    @Autowired
    Repositories.ActivityScores activityScores;
    @Autowired
    Repositories.ActivityRedeemCodes activityRedeemCodes;

    private User author;
    private User other;
    private User admin;

    // These MVC fixtures contain MP4 boxes but no decodable video track.
    private void stubVideoTranscode() throws Exception {
        var process = org.mockito.Mockito.mock(Process.class);
        org.mockito.Mockito.when(process.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS)).thenReturn(true);
        org.mockito.Mockito.doReturn(60.0).when(files)
                .probeVideoDurationSeconds(org.mockito.ArgumentMatchers.any(java.nio.file.Path.class));
        org.mockito.Mockito.doAnswer(invocation -> {
            java.nio.file.Files.copy(invocation.<java.nio.file.Path>getArgument(0),
                    invocation.<java.nio.file.Path>getArgument(1), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return process;
        }).when(files).startVideoTranscode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @BeforeEach
    void setup() {
        service.register("author", "password123");
        service.register("other", "password123");
        service.register("adminuser", "password123");
        author = service.user("author");
        other = service.user("other");
        admin = service.user("adminuser");
        admin.setAdmin(true);
        users.save(admin);
    }

    @Test
    @org.springframework.test.context.jdbc.Sql(statements = {
            "CREATE TABLE IF NOT EXISTS platform_groups (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(50), description VARCHAR(200), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
            "MERGE INTO platform_groups (id, name, created_at) KEY(id) VALUES (1, '回忆之风', CURRENT_TIMESTAMP)",
            "CREATE TABLE IF NOT EXISTS guide_snapshot (id TINYINT PRIMARY KEY, version BIGINT, nodes_json CLOB, group_id BIGINT)",
            "MERGE INTO guide_snapshot KEY(id) VALUES (1, 0, '[]', 1)",
            "CREATE TABLE IF NOT EXISTS guide_images (id CHAR(36) PRIMARY KEY, file_key VARCHAR(100), mime_type VARCHAR(32))"
    })
    void groupRenamePreservesCsrfAndReportsValidationErrors() throws Exception {
        jdbc.update("INSERT INTO platform_groups (id, name, created_at) VALUES (2, '已有群组', CURRENT_TIMESTAMP)");
        var administrator = user("adminuser").roles("ADMIN");
        var page = mvc.perform(get("/lab/admin").contextPath("/lab").with(administrator))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-group-edit-url=\"/lab/admin/groups/1/edit\"")))
                .andReturn().getResponse().getContentAsString();
        assertThat(page.substring(page.indexOf("id=\"group-edit-form\""), page.indexOf("id=\"cancel-group-edit\"")))
                .contains("name=\"_csrf\"");
        mvc.perform(post("/admin/groups/1/edit").with(administrator).param("name", "新名称"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/groups/1/edit").with(administrator).with(csrf()).param("name", "已有群组"))
                .andExpect(header().string("Location", "/admin?tab=groups-tab"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash().attributeExists("groupEditError"));
        mvc.perform(post("/admin/groups/1/edit").with(administrator).with(csrf())
                        .param("name", " 新名称 ").param("description", "新的简介"))
                .andExpect(header().string("Location", "/admin?tab=groups-tab"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash().attributeExists("groupEditSuccess"));
        entityManager.flush();
        assertThat(jdbc.queryForObject("SELECT name FROM platform_groups WHERE id = 1", String.class)).isEqualTo("新名称");
        assertThat(jdbc.queryForObject("SELECT description FROM platform_groups WHERE id = 1", String.class)).isEqualTo("新的简介");
    }

    @Test
    @org.springframework.test.context.jdbc.Sql(statements = {
            "CREATE TABLE IF NOT EXISTS platform_groups (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(50), description VARCHAR(200), created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)",
            "MERGE INTO platform_groups (id, name, created_at) KEY(id) VALUES (1, '回忆之风', CURRENT_TIMESTAMP)",
            "CREATE TABLE IF NOT EXISTS guide_snapshot (id TINYINT PRIMARY KEY, version BIGINT, nodes_json CLOB, group_id BIGINT)",
            "MERGE INTO guide_snapshot KEY(id) VALUES (1, 0, '[]', 1)",
            "CREATE TABLE IF NOT EXISTS guide_images (id CHAR(36) PRIMARY KEY, file_key VARCHAR(100), mime_type VARCHAR(32))"
    })
    void guideDirectoryAndMixedContentRequireAdminToEdit() throws Exception {
        var adminSession = user("adminuser").roles("ADMIN");
        var reader = user("other").roles("USER");
        mvc.perform(get("/lab/guides").contextPath("/lab").with(reader))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/lab/guides/images/")));
        String readerPage = mvc.perform(get("/guides").with(reader))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(readerPage).doesNotContain("id=\"guide-edit-toggle\"", "id=\"guide-add-root\"",
                "id=\"guide-add-dialog\"");
        String adminPage = mvc.perform(get("/guides").with(adminSession))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(adminPage).contains("id=\"guide-add-root\"", "id=\"guide-add-dialog\"",
                "id=\"guide-add-confirm\"", "保存</button>");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/guides/api/directory")
                .with(reader).with(csrf()).contentType("application/json").content("{\"version\":0,\"nodes\":[]}"))
                .andExpect(status().isForbidden());

        var png = new MockMultipartFile("file", "guide.png", "image/png", java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8t0AAAAASUVORK5CYII="));
        mvc.perform(multipart("/guides/api/images").file(png).with(reader).with(csrf()))
                .andExpect(status().isForbidden());
        String upload = mvc.perform(multipart("/guides/api/images").file(png).with(adminSession).with(csrf()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String imageId = new com.fasterxml.jackson.databind.ObjectMapper().readTree(upload).get("id").asText();
        String fileKey = jdbc.queryForObject("SELECT file_key FROM guide_images WHERE id = ?", String.class, imageId);
        try {
            String root = java.util.UUID.randomUUID().toString();
            String child = java.util.UUID.randomUUID().toString();
            var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
            var directory = mapper.createObjectNode().put("version", 0);
            var nodes = directory.putArray("nodes");
            nodes.addObject().put("id", root).putNull("parentId").put("title", "游戏入门").put("type", "folder");
            var article = nodes.addObject().put("id", child).put("parentId", root).put("title", "攻略示例")
                    .put("type", "guide");
            String directoryPath = "/guides/api/directory";
            String contentPath = "/guides/api/content/{id}";
            mvc.perform(put(directoryPath).with(adminSession).contentType("application/json")
                    .content(directory.toString())).andExpect(status().isForbidden());
            mvc.perform(put(contentPath, child).with(adminSession).with(csrf()).contentType("application/json")
                    .content("{\"version\":0,\"blocks\":[]}")).andExpect(status().isNotFound());
            mvc.perform(put(directoryPath).with(adminSession).with(csrf()).contentType("application/json")
                    .content(directory.toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.version").value(1));
            mvc.perform(put(directoryPath).with(adminSession).with(csrf()).contentType("application/json")
                    .content(directory.toString())).andExpect(status().isConflict());

            var body = mapper.createObjectNode().put("version", 1);
            var blocks = body.putArray("blocks");
            blocks.addObject().put("type", "paragraph").put("text", "第一段");
            blocks.addObject().put("type", "image").put("imageId", imageId).put("width", 45);
            String markdown = "## 游戏入门\n\n> **提示**\n\n![攻略截图](guides/images/" + imageId + ")\n";
            var markdownBlock = blocks.addObject().put("type", "markdown").put("text", 42);
            mvc.perform(put(contentPath, child).with(reader).with(csrf()).contentType("application/json")
                    .content(body.toString())).andExpect(status().isForbidden());
            mvc.perform(put(contentPath, child).with(adminSession).with(csrf()).contentType("application/json")
                    .content(body.toString())).andExpect(status().isBadRequest());
            markdownBlock.put("text", markdown);
            mvc.perform(put(contentPath, child).with(adminSession).with(csrf()).contentType("application/json")
                    .content(body.toString())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.version").value(2))
                    .andExpect(jsonPath("$.nodes[1].title").value("攻略示例"));
            mvc.perform(put(contentPath, child).with(adminSession).with(csrf()).contentType("application/json")
                    .content(body.toString())).andExpect(status().isConflict());

            directory.put("version", 2);
            var invalid = directory.deepCopy();
            invalid.withArray("nodes").addObject().put("id", java.util.UUID.randomUUID().toString())
                    .put("parentId", child).put("title", "攻略下的目录").put("type", "folder");
            mvc.perform(put(directoryPath).with(adminSession).with(csrf()).contentType("application/json")
                    .content(invalid.toString())).andExpect(status().isBadRequest());
            article.put("title", "已改名");
            mvc.perform(put(directoryPath).with(adminSession).with(csrf()).contentType("application/json")
                    .content(directory.toString())).andExpect(status().isOk());
            mvc.perform(get("/guides/api").with(reader)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.version").value(3))
                    .andExpect(jsonPath("$.nodes[1].title").value("已改名"))
                    .andExpect(jsonPath("$.nodes[1].blocks[2].text").value(markdown));
            String subfolderId = java.util.UUID.randomUUID().toString();
            String leafGuideId = java.util.UUID.randomUUID().toString();
            directory.put("version", 3);
            nodes.addObject().put("id", subfolderId).put("parentId", root).put("title", "进阶")
                    .put("type", "folder");
            nodes.addObject().put("id", leafGuideId).put("parentId", subfolderId).put("title", "进阶攻略")
                    .put("type", "guide");
            mvc.perform(put(directoryPath).with(adminSession).with(csrf()).contentType("application/json")
                    .content(directory.toString())).andExpect(status().isOk()).andExpect(jsonPath("$.version").value(4));
            mvc.perform(put(contentPath, subfolderId).with(adminSession).with(csrf()).contentType("application/json")
                    .content("{\"version\":4,\"blocks\":[]}")).andExpect(status().isBadRequest());
            String signedImage = "https://cdn.example.test/guide.png";
            org.mockito.Mockito.doReturn(java.util.Optional.of(signedImage)).when(files).temporaryUrl(fileKey, 1800);
            mvc.perform(get("/guides/images/{id}", imageId))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(header().string("Location", org.hamcrest.Matchers.not(signedImage)));
            mvc.perform(get("/guides/images/{id}", imageId).with(reader)).andExpect(status().isFound())
                    .andExpect(header().string("Location", signedImage))
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("max-age=300")));
            org.mockito.Mockito.doReturn(java.util.Optional.empty()).when(files).temporaryUrl(fileKey, 1800);
            mvc.perform(get("/guides/images/{id}", imageId).with(reader)).andExpect(status().isOk())
                    .andExpect(content().contentType("image/png")).andExpect(content().bytes(png.getBytes()));
        } finally {
            files.delete(fileKey);
        }
    }

    @Test
    void groupAvatarAppearsInSwitcherAndRecommendedCards() throws Exception {
        var group = new Model.PlatformGroup();
        group.setName("带头像群组");
        Long groupId = groups.saveAndFlush(group).getId();
        var fallbackGroup = new Model.PlatformGroup();
        fallbackGroup.setName("默认头像群组");
        groups.saveAndFlush(fallbackGroup);
        byte[] image = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8t0AAAAASUVORK5CYII=");
        var adminSession = user("adminuser").roles("ADMIN");
        var reader = user("other").roles("USER");
        try {
            mvc.perform(multipart("/admin/groups/{id}/edit", groupId)
                    .file(new MockMultipartFile("avatar", "group.png", "image/png", image))
                    .param("name", group.getName()).with(adminSession).with(csrf()))
                    .andExpect(header().string("Location", "/admin?tab=groups-tab"));
            entityManager.flush();
            assertThat(group.getAvatarType()).isEqualTo("image/png");
            org.mockito.Mockito.doReturn(java.util.Optional.of("https://cdn.example.test/image.png"))
                    .when(files).temporaryUrl(group.getAvatarKey(), 1800);
            var discussion = createPost(Review.APPROVED, Visibility.PUBLIC);
            discussion.setKind(Kind.DISCUSSION);
            discussion.setGroup(group);
            String postImageKey = "cos/discussion.png";
            String signedPostImage = "https://cdn.example.test/discussion.png";
            discussion.setOrderedImageLists(java.util.List.of(postImageKey), java.util.List.of("image/png"));
            posts.saveAndFlush(discussion);
            Long discussionId = discussion.getId();
            org.mockito.Mockito.doReturn(java.util.Optional.of(signedPostImage))
                    .when(files).temporaryUrl(postImageKey, 1800);
            discussion = createPost(Review.APPROVED, Visibility.PUBLIC);
            discussion.setKind(Kind.DISCUSSION);
            discussion.setGroup(fallbackGroup);
            posts.saveAndFlush(discussion);

            String path = "/lab/groups/" + groupId + "/avatar";
            String page = mvc.perform(get("/lab/recommended").contextPath("/lab").with(reader)
                    .sessionAttr("currentGroupId", fallbackGroup.getId()))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(page).contains("class=\"group-switch-option-label\"", "class=\"group-switch-icon\" src=\"" + path,
                    "class=\"group-switch-icon group-switch-placeholder\"");
            mvc.perform(get("/lab/groups/{id}/avatar", groupId).contextPath("/lab").with(reader))
                    .andExpect(status().isFound())
                    .andExpect(header().string("Location", "https://cdn.example.test/image.png"))
                    .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("max-age=300")));
            String batch = mvc.perform(get("/lab/recommended/api").contextPath("/lab").with(reader))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            assertThat(page).contains("<img class=\"feed-group-mark\" src=\"" + path + "\"");
            assertThat(batch).contains("<img class=\"feed-group-mark\" src=\"" + path + "\"",
                    "<span class=\"feed-group-mark\" aria-hidden=\"true\">", signedPostImage);
            assertThat(page).contains(signedPostImage);
            mvc.perform(get("/posts/{id}/images/0", discussionId).with(reader))
                    .andExpect(status().isFound())
                    .andExpect(header().string("Location", signedPostImage));
            Post restricted = posts.findById(discussionId).orElseThrow();
            restricted.setReview(Review.PENDING);
            posts.saveAndFlush(restricted);
            mvc.perform(get("/posts/{id}/images/0", discussionId).with(reader))
                    .andExpect(status().isForbidden())
                    .andExpect(header().doesNotExist("Location"));
            org.mockito.Mockito.doReturn(java.util.Optional.empty()).when(files).temporaryUrl(group.getAvatarKey(), 1800);
            mvc.perform(get(path).contextPath("/lab").with(reader)).andExpect(status().isOk())
                    .andExpect(content().contentType("image/png")).andExpect(content().bytes(image));
        } finally {
            if (group.getAvatarKey() != null) {
                files.delete(group.getAvatarKey());
            }
        }
    }

    @Test
    void asyncPostInteractionsReturnStateAndKeepPageRenderedInPlace() throws Exception {
        Post post = createPost(Review.APPROVED, Visibility.PUBLIC);
        String detail = mvc.perform(get("/posts/{id}", post.getId()).with(user("other").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("class=\"like-form\"")))
                .andReturn().getResponse().getContentAsString();
        assertThat(detail.indexOf("class=\"post-engagement\"")).isGreaterThan(detail.indexOf("内容"));
        assertThat(detail).contains("name=\"_csrf\"");
        mvc.perform(post("/posts/{id}/like", post.getId()).with(user("other").roles("USER")).with(csrf())
                        .header("X-Post-Interaction", "fragment"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.liked").value(true)).andExpect(jsonPath("$.likeCount").value(1));
        mvc.perform(post("/posts/{id}/comments", post.getId()).with(user("other").roles("USER")).with(csrf())
                        .header("X-Post-Interaction", "fragment").param("body", "不刷新页面的评论"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.author").value("other"))
                .andExpect(jsonPath("$.body").value("不刷新页面的评论")).andExpect(jsonPath("$.commentCount").value(1));
    }

    @Test
    void administratorCanPinAndUnpinDiscussionFromRecommendedFeed() throws Exception {
        PlatformGroup group = new PlatformGroup();
        group.setName("置顶测试群组");
        Post discussion = createPost(Review.APPROVED, Visibility.PUBLIC);
        discussion.setKind(Kind.DISCUSSION);
        discussion.setGroup(groups.save(group));
        posts.saveAndFlush(discussion);

        var administrator = user(admin.getUsername()).roles("ADMIN");
        var reader = user(other.getUsername()).roles("USER");
        String pinUrl = "/recommended/" + discussion.getId() + "/pin";
        mvc.perform(get("/recommended").with(administrator))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("action=\"" + pinUrl + "\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("aria-label=\"置顶帖子\"")));
        mvc.perform(get("/recommended").with(reader))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString(pinUrl))));
        mvc.perform(post(pinUrl).with(reader).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(pinUrl).with(administrator)).andExpect(status().isForbidden());
        mvc.perform(post(pinUrl).with(administrator).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/recommended"));
        assertThat(posts.findById(discussion.getId()).orElseThrow().isRecommendedPinned()).isTrue();
        mvc.perform(get("/recommended").with(administrator))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("aria-label=\"取消帖子置顶\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("class=\"feed-pin-badge\"")));
        mvc.perform(post(pinUrl).with(administrator).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(posts.findById(discussion.getId()).orElseThrow().isRecommendedPinned()).isFalse();
    }

    @Test
    void interactionsCreateManualReadNotificationsAndSharePublicDetails() throws Exception {
        var owner = user("author").roles("USER");
        var actor = user("other").roles("USER");
        Post discussion = createPost(Review.APPROVED, Visibility.PUBLIC);
        discussion.setKind(Kind.DISCUSSION);
        discussion.setTitle("社区帖子");
        discussion.setBody("值得分享的帖子");
        Model.PlatformGroup group = new Model.PlatformGroup();
        group.setName("消息群组");
        discussion.setGroup(groups.saveAndFlush(group));
        posts.saveAndFlush(discussion);
        Post blog = createPost(Review.APPROVED, Visibility.PUBLIC);
        blog.setTitle("新星文章");
        posts.saveAndFlush(blog);
        Post video = createPost(Review.APPROVED, Visibility.PUBLIC);
        video.setKind(Kind.VIDEO);
        video.setTitle("星海视频");
        posts.saveAndFlush(video);

        service.toggleLike(other, discussion.getId());
        service.toggleLike(other, blog.getId());
        service.toggleLike(other, video.getId());
        for (Post post : java.util.List.of(discussion, blog, video)) {
            long beforeComments = comments.countByPost(post);
            service.comment(other, post.getId(), null, "来自其他作者的评论");
            Model.Comment root = comments.findByPostAndParentIsNullOrderByCreatedAtDesc(post).get(0);
            service.comment(author, post.getId(), root.getId(), "作者回复");
            assertThat(comments.countByPost(post)).isEqualTo(beforeComments + 2);
            assertThat(comments.findByParentOrderByCreatedAtAsc(root)).hasSize(1);
        }
        service.toggleLike(author, blog.getId());

        String share = mvc.perform(get("/posts/{id}", blog.getId()).with(owner))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("转发到 QQ")))
                .andReturn().getResponse().getContentAsString();
        org.hamcrest.MatcherAssert.assertThat(share, org.hamcrest.Matchers.stringContainsInOrder(
                "connect.qq.com/widget/shareqq/index.html", blog.getId().toString(), "&amp;title=", "&amp;summary="));
        assertThat(share).doesNotContain("https://example.invalid");
        mvc.perform(get("/posts/{id}", video.getId()).with(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("转发到 QQ")));
        mvc.perform(get("/posts/{id}", discussion.getId()).with(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("转发到 QQ")));
        Post pending = createPost(Review.PENDING, Visibility.PUBLIC);
        mvc.perform(get("/posts/{id}", pending.getId()).with(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("转发到 QQ"))));

        String inbox = mvc.perform(get("/messages").with(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-comment-badge")))
                .andReturn().getResponse().getContentAsString();
        assertThat(inbox).contains("data-csrf-header=\"X-CSRF-TOKEN\"", "data-csrf-token=\"");
        assertThat(inbox).contains("来自其他作者的评论", "帖子", "文章", "视频", "标记为已读");
        assertThat(share.replace("connect.qq.com/widget/shareqq/index.html", "")).doesNotContain("connect.qq.com");
        mvc.perform(get("/posts/{id}", pending.getId()).with(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-copy-post-link")));
        entityManager.flush();
        java.util.regex.Pattern notificationId = java.util.regex.Pattern.compile("data-notification-id=\"(\\d+)\"");
        java.util.regex.Matcher ids = notificationId.matcher(inbox);
        assertThat(ids.find()).isTrue();
        entityManager.flush();
        Long firstNotification = Long.valueOf(ids.group(1));
        mvc.perform(post("/messages/{id}/read", firstNotification).with(owner))
                .andExpect(status().isForbidden());
        mvc.perform(post("/messages/{id}/read", firstNotification).with(user("other").roles("USER")).with(csrf()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/messages/{id}/read", firstNotification).with(owner))
                .andExpect(status().isMethodNotAllowed());
        mvc.perform(post("/messages/read-all").param("tab", "comment").with(user("other").roles("USER")).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(0));
        String likes = mvc.perform(get("/messages").param("tab", "like").with(owner)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        org.hamcrest.MatcherAssert.assertThat(likes, org.hamcrest.Matchers.stringContainsInOrder(
                "赞了你的视频《星海视频》", "赞了你的文章《新星文章》", "赞了你的帖子《社区帖子》"));
        assertThat(inbox).contains("我的消息", "收到的赞");
        java.util.regex.Matcher likeIds = notificationId.matcher(likes);
        assertThat(likeIds.find()).isTrue();
        Long firstLike = Long.valueOf(likeIds.group(1));
        entityManager.flush();
        mvc.perform(post("/messages/{id}/read", firstLike).with(user("other").roles("USER")).with(csrf()))
                .andExpect(status().isBadRequest());
        entityManager.flush();
        mvc.perform(post("/messages/read-all").param("tab", "like").with(owner).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.likeUnread").value(0));
        assertThat(notificationService.unreadCount(author)).isEqualTo(3);
        mvc.perform(post("/messages/read-all").param("tab", "comment").with(owner).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(0));
        assertThat(notificationService.unreadCount(author)).isZero();
        mvc.perform(get("/messages").with(owner)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-comment-badge hidden")));
    }

    @Test
    @org.springframework.test.context.jdbc.Sql(statements = {
            "CREATE TABLE IF NOT EXISTS guide_snapshot (id BIGINT AUTO_INCREMENT PRIMARY KEY, version BIGINT, "
                    + "nodes_json CLOB, group_id BIGINT)"
    })
    void botSearchesOnlyPublicApprovedPostsAndGuides() {
        Post blog = createPost(Review.APPROVED, Visibility.PUBLIC);
        blog.setTitle("蓝宝石获取指南");
        blog.setBody("每日任务可以领取蓝宝石和星币");
        posts.saveAndFlush(blog);
        Post video = createPost(Review.APPROVED, Visibility.PUBLIC);
        video.setKind(Kind.VIDEO);
        video.setTitle("蓝宝石副本视频");
        video.setBody("演示蓝宝石副本通关");
        posts.saveAndFlush(video);
        Post privatePost = createPost(Review.APPROVED, Visibility.PRIVATE);
        privatePost.setTitle("蓝宝石私密记录");
        privatePost.setBody("蓝宝石内部测试");
        posts.saveAndFlush(privatePost);
        Post pending = createPost(Review.PENDING, Visibility.PUBLIC);
        pending.setTitle("蓝宝石未审核内容");
        pending.setBody("蓝宝石待审核");
        posts.saveAndFlush(pending);

        PlatformGroup group = new PlatformGroup();
        group.setName("蓝宝石攻略组");
        groups.saveAndFlush(group);
        String nodes = "[{\"id\":\"g1\",\"parentId\":null,\"title\":\"蓝宝石养成路线\",\"type\":\"guide\","
                + "\"blocks\":[{\"type\":\"markdown\",\"text\":\"蓝宝石可以通过每日活动和副本获取\"}]}]";
        jdbc.update("MERGE INTO guide_snapshot (id, version, nodes_json, group_id) KEY(id) VALUES (?, 0, ?, ?)",
                900, nodes, group.getId());

        var results = botContentService.search("蓝宝石怎么获得");
        assertThat(results).extracting(BotContent::title)
                .contains("蓝宝石获取指南", "蓝宝石副本视频", "蓝宝石养成路线（蓝宝石攻略组攻略）")
                .doesNotContain("蓝宝石私密记录", "蓝宝石未审核内容");
        assertThat(results).extracting(BotContent::type).contains("文章", "视频", "攻略");
        var blogResult = results.stream().filter(item -> item.title().equals("蓝宝石获取指南"))
                .findFirst().orElseThrow();
        assertThat(blogResult.url()).isEqualTo(botProperties.getPublicUrl() + "/posts/" + blog.getId());
        var guideResult = results.stream().filter(item -> item.title().equals("蓝宝石养成路线（蓝宝石攻略组攻略）"))
                .findFirst().orElseThrow();
        assertThat(guideResult.url()).isEqualTo(botProperties.getPublicUrl() + "/guides");
    }

    @Test
    void oneBotGatewayOnlyAnswersMentionInConfiguredGroup() throws Exception {
        BotProperties properties = new BotProperties();
        properties.setGroupId(1082825670L);
        properties.setSelfId(10001L);
        BotService botService = org.mockito.Mockito.mock(BotService.class);
        org.mockito.Mockito.when(botService.reply("1082825670", "88888", "蓝宝石怎么获得")).thenReturn("建议查看站内攻略");
        org.mockito.Mockito.when(botService.reply("1082825670", "77777", "蓝宝石怎么获得")).thenReturn("另一条回答");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        OneBotGateway gateway = new OneBotGateway(properties, botService, mapper);

        var arrayEvent = mapper.readTree("{\"post_type\":\"message\",\"message_type\":\"group\",\"self_id\":10001,"
                + "\"group_id\":1082825670,\"user_id\":88888,\"message\":["
                + "{\"type\":\"at\",\"data\":{\"qq\":\"10001\"}},"
                + "{\"type\":\"text\",\"data\":{\"text\":\" 蓝宝石怎么获得\"}}]}");
        var reply = gateway.buildReply(arrayEvent).orElseThrow();
        assertThat(reply.groupId()).isEqualTo(1082825670L);
        assertThat(reply.text()).isEqualTo("建议查看站内攻略");

        var cqEvent = mapper.readTree("{\"post_type\":\"message\",\"message_type\":\"group\",\"self_id\":10001,"
                + "\"group_id\":1082825670,\"user_id\":77777,\"message\":\"[CQ:at,qq=10001] 蓝宝石怎么获得\"}");
        assertThat(gateway.buildReply(cqEvent)).isPresent();

        var otherGroup = mapper.readTree("{\"post_type\":\"message\",\"message_type\":\"group\",\"self_id\":10001,"
                + "\"group_id\":123456,\"user_id\":88888,\"message\":["
                + "{\"type\":\"at\",\"data\":{\"qq\":\"10001\"}},{\"type\":\"text\",\"data\":{\"text\":\"蓝宝石怎么获得\"}}]}");
        assertThat(gateway.buildReply(otherGroup)).isEmpty();

        var noMention = mapper.readTree("{\"post_type\":\"message\",\"message_type\":\"group\",\"self_id\":10001,"
                + "\"group_id\":1082825670,\"user_id\":88888,\"message\":["
                + "{\"type\":\"text\",\"data\":{\"text\":\"蓝宝石怎么获得\"}}]}");
        assertThat(gateway.buildReply(noMention)).isEmpty();

        var mentionOther = mapper.readTree("{\"post_type\":\"message\",\"message_type\":\"group\",\"self_id\":10001,"
                + "\"group_id\":1082825670,\"user_id\":88888,\"message\":["
                + "{\"type\":\"at\",\"data\":{\"qq\":\"99999\"}},{\"type\":\"text\",\"data\":{\"text\":\"蓝宝石怎么获得\"}}]}");
        assertThat(gateway.buildReply(mentionOther)).isEmpty();
    }

    @Test
    void botLlmClientUsesOpenAiCompatibleEndpoint() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var requestBody = new java.util.concurrent.atomic.AtomicReference<String>();
        var authorization = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = "{\"choices\":[{\"message\":{\"content\":\"来自模型的回答\"}}]}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            BotProperties properties = new BotProperties();
            properties.getLlm().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            properties.getLlm().setApiKey("test-key");
            properties.getLlm().setModel("deepseek-chat");
            BotLlmClient client = new BotLlmClient(properties, new com.fasterxml.jackson.databind.ObjectMapper());
            var answer = client.answer("蓝宝石怎么获得", java.util.List.of(
                    new BotContent("攻略", "蓝宝石养成", "每日活动获取", "http://example.test/guides", 1)));
            assertThat(answer).contains("来自模型的回答");
            assertThat(authorization.get()).isEqualTo("Bearer test-key");
            assertThat(requestBody.get()).contains("deepseek-chat", "蓝宝石怎么获得", "蓝宝石养成")
                    .doesNotContain("http://example.test/guides");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void botServiceFallsBackWithoutLinksWhenModelUnavailable() {
        BotProperties properties = new BotProperties();
        properties.setCooldownSeconds(0);
        properties.setPublicUrl("http://example.test/");
        BotContentService contentService = org.mockito.Mockito.mock(BotContentService.class);
        BotLlmClient llmClient = org.mockito.Mockito.mock(BotLlmClient.class);
        org.mockito.Mockito.when(contentService.search("蓝宝石讨论")).thenReturn(java.util.List.of(
                new BotContent("帖子", "蓝宝石讨论", "摘要", "http://example.test/posts/9", 1)));
        BotService botService = new BotService(properties, contentService, llmClient);

        String fallback = botService.reply("1", "2", "蓝宝石讨论");
        assertThat(fallback).contains("站内找到这些相关内容", "蓝宝石讨论", "摘要")
                .doesNotContain("http://", "https://");
        String missing = botService.reply("1", "2", "没有的内容");
        assertThat(missing).contains("暂时没有找到", "站内搜索")
                .doesNotContain("http://", "https://");
    }

    @Test
    void botServiceRemovesLinksFromModelAnswer() {
        BotProperties properties = new BotProperties();
        properties.setCooldownSeconds(0);
        BotContentService contentService = org.mockito.Mockito.mock(BotContentService.class);
        BotLlmClient llmClient = org.mockito.Mockito.mock(BotLlmClient.class);
        org.mockito.Mockito.when(contentService.search("蓝宝石讨论")).thenReturn(java.util.List.of(
                new BotContent("帖子", "蓝宝石讨论", "摘要", "http://example.test/posts/9", 1)));
        org.mockito.Mockito.when(llmClient.answer(org.mockito.ArgumentMatchers.eq("蓝宝石讨论"),
                org.mockito.ArgumentMatchers.anyList())).thenReturn(java.util.Optional.of(
                        "请查看 [蓝宝石攻略](https://example.test/guides) 或 https://example.test/posts/9 了解详情。"));
        BotService botService = new BotService(properties, contentService, llmClient);

        String reply = botService.reply("1", "2", "蓝宝石讨论");
        assertThat(reply).contains("蓝宝石攻略", "了解详情").doesNotContain("http://", "https://", "example.test");
    }

    private void fixActivityDate(String date) {
        java.time.Instant instant = java.time.LocalDate.parse(date)
                .atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant();
        org.mockito.Mockito.doReturn(instant).when(clock).instant();
    }

    private Post createPost(Review status, Visibility visibility) {
        Post p = new Post();
        p.setAuthor(author);
        p.setKind(Kind.BLOG);
        p.setTitle("星空");
        p.setBody("内容");
        p.setVisibility(visibility);
        p.setReview(status);
        return posts.saveAndFlush(p);
    }

    private org.springframework.mock.web.MockHttpSession loginSession(String username, String password) throws Exception {
        return (org.springframework.mock.web.MockHttpSession) mvc.perform(post("/login").with(csrf())
                .param("username", username).param("password", password))
                .andExpect(header().string("Location", "/recommended"))
                .andReturn().getRequest().getSession(false);
    }

    @Test
    void profileChangesInvalidateAllExistingSessionsAndPreserveIdentity() throws Exception {
        var first = loginSession("author", "password123");
        var second = loginSession("author", "password123");
        Long id = author.getId();
        mvc.perform(get("/profile").session(first)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("个人信息")));
        mvc.perform(post("/profile").session(first).param("username", "新名字123").param("signature", "签名"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/profile").session(first).with(csrf()).param("username", "新名字123").param("signature", "签名"))
                .andExpect(header().string("Location", "/login?changed"));
        assertThat(service.user("新名字123").getId()).isEqualTo(id);
        assertThat(service.user("新名字123").getSignature()).isEqualTo("签名");
        service.register("author", "password123");
        mvc.perform(get("/profile").session(second)).andExpect(status().is3xxRedirection());
        var renamed = loginSession("新名字123", "password123");
        mvc.perform(post("/profile").session(renamed).with(csrf()).param("username", "新名字123").param("signature", ""))
                .andExpect(header().string("Location", "/profile?saved"));
        assertThat(service.user("新名字123").getSignature()).isNull();
        mvc.perform(get("/profile").session(renamed)).andExpect(status().isOk());
    }

    @Test
    void passwordChangesRequireOldPasswordAndInvalidateOtherSessions() throws Exception {
        var first = loginSession("author", "password123");
        var second = loginSession("author", "password123");
        mvc.perform(post("/profile/password").session(first).with(csrf()).param("oldPassword", "wrong")
                .param("newPassword", "newpassword123").param("confirmPassword", "newpassword123"))
                .andExpect(status().isBadRequest()).andExpect(content().string(org.hamcrest.Matchers.containsString("旧密码不正确")));
        mvc.perform(post("/profile/password").session(first).with(csrf()).param("oldPassword", "password123")
                .param("newPassword", "newpassword123").param("confirmPassword", "newpassword123"))
                .andExpect(header().string("Location", "/login?changed"));
        mvc.perform(get("/profile").session(second)).andExpect(status().is3xxRedirection());
        mvc.perform(post("/login").with(csrf()).param("username", "author").param("password", "password123"))
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/login?error")));
        loginSession("author", "newpassword123");
    }

    @Test
    void profileRejectsInvalidNamesAndProtectsBuiltInAdmin() throws Exception {
        mvc.perform(post("/profile").with(user("author")).with(csrf()).param("username", "other"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/profile").with(user("author")).with(csrf()).param("username", "坏!名字"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/profile").with(user("author")).with(csrf()).param("username", "author")
                .param("signature", "长".repeat(201))).andExpect(status().isBadRequest());
        mvc.perform(post("/profile").with(user("aolaAdmin").roles("ADMIN")).with(csrf()).param("username", "renamedAdmin"))
                .andExpect(status().isBadRequest());
        String original = service.user("aolaAdmin").getPassword();
        service.changePassword(service.user("aolaAdmin"), "aolaResource", "newpassword123");
        new SecurityConfig().bootstrapAdmin(users, new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()).run(null);
        assertThat(service.user("aolaAdmin").getPassword()).isNotEqualTo(original);
        assertThat(new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
                .matches("newpassword123", service.user("aolaAdmin").getPassword())).isTrue();
    }

    @Test
    void chineseUsernamesCanRegisterAndLogin() throws Exception {
        mvc.perform(post("/register").with(csrf()).param("username", "奥拉伙伴123")
                .param("password", "password123"))
                .andExpect(status().is3xxRedirection());
        assertThat(service.user("奥拉伙伴123").getUsername()).isEqualTo("奥拉伙伴123");
        mvc.perform(post("/register").with(csrf()).param("username", "奥拉伙伴123")
                .param("password", "password123"))
                .andExpect(status().isBadRequest());
        var login = mvc.perform(post("/login").with(csrf()).param("username", "奥拉伙伴123")
                .param("password", "password123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/recommended"))
                .andReturn();
        mvc.perform(get("/dashboard").session((org.springframework.mock.web.MockHttpSession) login.getRequest().getSession(false)))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("奥拉伙伴123")));
        mvc.perform(post("/register").with(csrf()).param("username", "奥拉!伙伴")
                .param("password", "password123"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void registrationCannotCreateAdminAndCsrfIsRequired() throws Exception {
        mvc.perform(post("/register").param("username", "newuser").param("password", "password123")
                .param("admin", "true"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/register").with(csrf()).param("username", "newuser").param("password", "password123")
                .param("admin", "true"))
                .andExpect(status().is3xxRedirection());
        assertThat(service.user("newuser").isAdmin()).isFalse();
        mvc.perform(post("/register").with(csrf()).param("username", "aolaAdmin")
                .param("password", "password123"))
                .andExpect(status().isBadRequest());
        assertThat(users.findByUsername("aolaAdmin")).isPresent();
        assertThat(users.findByUsername("aolaAdmin").orElseThrow().isAdmin()).isTrue();
        mvc.perform(post("/admin/tags").with(user("other").roles("USER")).with(csrf()).param("name", "tag"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminLoginRequiresVerificationCode() throws Exception {
        mvc.perform(post("/login").with(csrf())
                .param("username", "aolaAdmin")
                .param("password", "aolaResource")
                .param("verificationCode", "wrong"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("/login?error")));

        mvc.perform(post("/login").with(csrf())
                .param("username", "aolaAdmin")
                .param("password", "aolaResource")
                .param("verificationCode", "5aWl5ouJ5pif5oCA5pen6LWE5rqQ5pW05ZCI"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/recommended"));
    }

    @Test
    void ordinaryUserCanLoginWithoutVerificationCode() throws Exception {
        var loginResult = mvc.perform(post("/login").with(csrf())
                .param("username", "author")
                .param("password", "password123"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/recommended"))
                .andReturn();

        org.springframework.mock.web.MockHttpSession session =
                (org.springframework.mock.web.MockHttpSession) loginResult.getRequest().getSession(false);
        assertThat(session.getAttribute("showLoginWelcome")).isEqualTo(true);
        mvc.perform(get("/recommended").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "这里是Aola Star Lab，是一个奥拉星怀旧社区网站，目前包括发布文章、发布视频、资源下载等功能，后续会持续更新，感谢大家的支持！开发者：Jasonare")));
        mvc.perform(get("/recommended").session(session))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("alert(\"这里是Aola Star Lab"))));
    }

    @Test
    void reviewVisibilityAndFriendshipAreSymmetric() throws Exception {
        Post p = createPost(Review.PENDING, Visibility.PUBLIC);
        assertThat(service.canView(other, p)).isFalse();
        assertThat(service.canView(author, p)).isTrue();
        assertThat(service.canView(admin, p)).isTrue();
        mvc.perform(get("/posts/{id}", p.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk());
        assertThat(posts.findById(p.getId()).orElseThrow().getViewCount()).isZero();
        mvc.perform(get("/posts/{id}", p.getId()).with(user("other").roles("USER")))
                .andExpect(status().isForbidden());
        service.review(p.getId(), true, null);
        assertThat(service.canView(other, p)).isTrue();
        p.setVisibility(Visibility.FRIENDS);
        posts.saveAndFlush(p);
        assertThat(service.canView(other, p)).isFalse();
        service.requestFriend(author, "other");
        Friendship f = friendships.findAll().get(0);
        assertThatThrownBy(() -> service.acceptFriend(author, f.getId()))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        service.acceptFriend(other, f.getId());
        assertThat(service.friends(author, other)).isTrue();
        assertThat(service.friends(other, author)).isTrue();
        assertThat(service.canView(other, p)).isTrue();
        mvc.perform(get("/posts/{id}", p.getId()).with(user("other").roles("USER")))
                .andExpect(status().isOk());
        assertThat(posts.findById(p.getId()).orElseThrow().getViewCount()).isEqualTo(1);
    }

    @Test
    void rejectedPostMustHaveReasonAndEditingResubmits() {
        Post p = createPost(Review.PENDING, Visibility.PUBLIC);
        assertThatThrownBy(() -> service.review(p.getId(), false, " "))
                .isInstanceOf(IllegalArgumentException.class);
        service.review(p.getId(), false, "请修改");
        assertThat(p.getReview()).isEqualTo(Review.REJECTED);
        assertThat(p.getRejectionReason()).isEqualTo("请修改");
        service.savePost(p, author, Kind.BLOG, "新标题", "这是用于测试文章重新提交的正文内容，长度超过一百个字符，确保文章正文校验符合正式发布规则。这里继续补充一些内容，避免测试文本过短而被拒绝。abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789测试测试测试", Visibility.PUBLIC, null);
        assertThat(p.getReview()).isEqualTo(Review.PENDING);
        assertThat(p.getRejectionReason()).isNull();
    }

    @Test
    void blogImagesCanBeAddedRetainedAndRemovedFromEditor() throws Exception {
        PlatformGroup group = new PlatformGroup();
        group.setName("测试群组");
        groups.saveAndFlush(group);
        byte[] pngBytes = new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1};
        MockMultipartFile firstImage = new MockMultipartFile("files", "first.png", "image/png", pngBytes);
        MockMultipartFile secondImage = new MockMultipartFile("files", "second.png", "image/png", pngBytes);
        mvc.perform(multipart("/posts/save").file(firstImage).file(secondImage)
                .with(user("author").roles("USER")).with(csrf())
                .param("kind", "BLOG").param("title", "多图文章")
                .param("body", "这是一篇带图片的测试文章，正文内容超过一百个字符，用于验证图片添加、保留和删除流程不会绕过文章正文长度校验。这里补充更多测试文字以满足发布要求。abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789")
                .param("visibility", "PUBLIC")
                .param("imageSelectionProvided", "true"))
                .andExpect(status().is3xxRedirection());
        Post blog = posts.findAll().stream().filter(post -> post.getTitle().equals("多图文章")).findFirst().orElseThrow();
        assertThat(blog.getImageKeys()).hasSize(2);
        String removedKey = blog.getImageKeys().get(0);
        String retainedKey = blog.getImageKeys().get(1);

        mvc.perform(multipart("/posts/save").with(user("author").roles("USER")).with(csrf())
                .param("id", blog.getId().toString()).param("kind", "BLOG").param("title", "多图文章")
                .param("visibility", "PUBLIC").param("imageSelectionProvided", "true")
                .param("retainedImageIndexes", "1"))
                .andExpect(status().is3xxRedirection());
        Post updated = posts.findById(blog.getId()).orElseThrow();
        assertThat(updated.getImageKeys()).containsExactly(retainedKey);
        assertThatThrownBy(() -> files.load(removedKey)).isInstanceOf(IllegalArgumentException.class);
        assertThat(files.load(retainedKey).exists()).isTrue();

        mvc.perform(multipart("/posts/save").with(user("author").roles("USER")).with(csrf())
                .param("id", blog.getId().toString()).param("kind", "BLOG").param("title", "多图文章")
                .param("visibility", "PUBLIC").param("imageSelectionProvided", "true"))
                .andExpect(status().is3xxRedirection());
        assertThat(posts.findById(blog.getId()).orElseThrow().getImageKeys()).isEmpty();
    }

    @Test
    void articleLightboxUsesAuthorizedImageUrlsWithContextPath() throws Exception {
        Post blog = createPost(Review.PENDING, Visibility.PUBLIC);
        String path = "/lab/posts/" + blog.getId();
        String empty = mvc.perform(get(path).contextPath("/lab").with(user("author").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(empty).doesNotContain("id=\"article-lightbox\"");

        blog.getImageKeys().add("first");
        blog.getImageTypes().add("image/png");
        posts.saveAndFlush(blog);
        String single = mvc.perform(get(path).contextPath("/lab").with(user("author").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String firstUrl = "/lab/posts/" + blog.getId() + "/images/0";
        assertThat(single).contains("id=\"article-lightbox\"", "href=\"" + firstUrl + "\"",
                "src=\"" + firstUrl + "\"", "aria-haspopup=\"dialog\"")
                .doesNotContain("download=");
        blog.getImageKeys().add("second");
        blog.getImageTypes().add("image/png");
        posts.saveAndFlush(blog);
        String multiple = mvc.perform(get(path).contextPath("/lab").with(user("author").roles("USER")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(multiple).contains("/lab/posts/" + blog.getId() + "/images/1", "id=\"lightbox-prev\"",
                "id=\"lightbox-next\"", "id=\"lightbox-error\"");
        mvc.perform(get(path).contextPath("/lab").with(user("other").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get(path + "/images/0").contextPath("/lab").with(user("other").roles("USER")))
                .andExpect(status().isForbidden());
    }

    @Test
    void orderedImagesPersistAndRejectInvalidOrders() throws Exception {
        Post blog = createPost(Review.PENDING, Visibility.PUBLIC);
        blog.getImageKeys().add("legacy-first");
        blog.getImageTypes().add("image/png");
        blog.getImageKeys().add("legacy-second");
        blog.getImageTypes().add("image/jpeg");
        posts.saveAndFlush(blog);
        PlatformGroup group = new PlatformGroup();
        group.setName("排序测试群组");
        blog.setGroup(groups.saveAndFlush(group));
        Long id = blog.getId();
        entityManager.clear();
        assertThat(posts.findById(id).orElseThrow().getOrderedImages()).isNull();
        MockMultipartFile image = new MockMultipartFile("files", "new.png", "image/png",
                new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1});
        mvc.perform(multipart("/posts/save").file(image).with(user("author").roles("USER")).with(csrf())
                .param("id", id.toString()).param("kind", "BLOG").param("title", "排序")
                .param("body", "这是一篇用于验证文章图片排序持久化的测试正文，长度超过一百个字符，确保图片顺序测试不会因为新的文章正文长度规则而失败。这里补充测试内容。")
                .param("visibility", "PUBLIC").param("imageOrderProvided", "true")
                .param("imageOrder", "old:1", "new:0", "old:0"))
                .andExpect(status().is3xxRedirection());
        posts.flush();
        entityManager.clear();
        Post reloaded = posts.findById(id).orElseThrow();
        assertThat(reloaded.getImageKeys()).hasSize(3);
        assertThat(reloaded.getImageKeys().get(0)).isEqualTo("legacy-second");
        assertThat(reloaded.getImageKeys().get(2)).isEqualTo("legacy-first");
        assertThat(reloaded.getImageTypes()).containsExactly("image/jpeg", "image/png", "image/png");
        String newKey = reloaded.getImageKeys().get(1);
        mvc.perform(multipart("/posts/save").with(user("author").roles("USER")).with(csrf())
                .param("id", id.toString()).param("kind", "BLOG").param("title", "排序")
                .param("body", "这是一篇用于验证文章图片排序持久化的测试正文，长度超过一百个字符，确保图片顺序测试不会因为新的文章正文长度规则而失败。这里补充测试内容。")
                .param("visibility", "PUBLIC").param("imageOrderProvided", "true")
                .param("imageOrder", "old:0", "old:0"))
                .andExpect(status().isBadRequest());
        assertThat(posts.findById(id).orElseThrow().getImageKeys()).containsExactly("legacy-second", newKey, "legacy-first");
        files.delete(newKey);
    }

    @jakarta.persistence.PersistenceContext
    jakarta.persistence.EntityManager entityManager;

    @Test
    void videoEndpointSupportsByteRangesAfterVisibilityCheck() throws Exception {
        stubVideoTranscode();
        byte[] videoBytes = new byte[]{0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4,
                0, 0, 0, 9, 'm', 'd', 'a', 't', 5,
                0, 0, 0, 8, 'm', 'o', 'o', 'v'};
        int videoLength = videoBytes.length;
        FileStore.Stored stored = files.save(new MockMultipartFile("file", "clip.mp4", "video/mp4", videoBytes), "video");
        videoBytes = java.nio.file.Files.readAllBytes(files.load(stored.key()).getFile().toPath());
        PlatformGroup videoGroup = new PlatformGroup();
        videoGroup.setName("Range测试群组");
        videoGroup = groups.saveAndFlush(videoGroup);
        Post video = createPost(Review.APPROVED, Visibility.PUBLIC);
        video.setKind(Kind.VIDEO);
        video.setGroup(videoGroup);
        video.setFileKey(stored.key());
        video.setFileType(stored.type());
        byte[] coverBytes = {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1};
        FileStore.Stored cover = files.save(new MockMultipartFile("cover", "cover.png", "image/png", coverBytes), "cover");
        video.setCoverKey(cover.key());
        video.setCoverType(cover.type());
        posts.saveAndFlush(video);
        try {
            mvc.perform(get("/posts/{id}/cover", video.getId()).with(user("other").roles("USER")))
                    .andExpect(status().isOk()).andExpect(content().contentType("image/png"))
                    .andExpect(content().bytes(coverBytes));
            mvc.perform(get("/lab/posts/{id}", video.getId()).contextPath("/lab").with(user("author").roles("USER")))
                    .andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("preload=\"none\"")))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString(
                            "poster=\"/lab/posts/" + video.getId() + "/cover\"")));
            video.setVisibility(Visibility.PRIVATE);
            posts.saveAndFlush(video);
            mvc.perform(get("/posts/{id}/cover", video.getId()).with(user("other").roles("USER")))
                    .andExpect(status().isForbidden());
            video.setVisibility(Visibility.PUBLIC);
            posts.saveAndFlush(video);
        } finally {
            files.delete(cover.key());
        }
        var videoSession = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/switch-group").session(videoSession).with(user("author")).with(csrf())
                        .param("groupId", videoGroup.getId().toString()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/posts?kind=VIDEO").session(videoSession).with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/posts/" + video.getId() + "/cover")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("/posts/" + video.getId() + "/file"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("<video"))));

        mvc.perform(get("/posts/{id}/file", video.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("Content-Disposition", "inline"))
                .andExpect(header().string("Content-Type", "video/mp4"))
                .andExpect(header().string("Content-Length", Integer.toString(videoBytes.length)))
                .andExpect(content().bytes(videoBytes));
        mvc.perform(get("/posts/{id}/file", video.getId()).with(user("author").roles("USER"))
                .header("Range", "bytes=4-7"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 4-7/" + videoLength))
                .andExpect(header().string("Content-Length", "4"))
                .andExpect(content().bytes(new byte[]{'f', 't', 'y', 'p'}));
        mvc.perform(get("/posts/{id}/file", video.getId()).with(user("author").roles("USER"))
                .header("Range", "bytes=" + videoLength + "-" + (videoLength + 4)))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string("Content-Range", "bytes */" + videoLength));
        mvc.perform(get("/posts/{id}/file", video.getId()).with(user("author").roles("USER"))
                .header("Range", "bytes=-4"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes " + (videoLength - 4) + "-" + (videoLength - 1) + "/" + videoLength))
                .andExpect(content().bytes(java.util.Arrays.copyOfRange(videoBytes, videoLength - 4, videoLength)));
        mvc.perform(get("/posts/{id}/file", video.getId()).with(user("author").roles("USER"))
                .header("Range", "bytes=0-1,4-5"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string("Content-Range", "bytes */" + videoLength));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head(
                "/posts/{id}/file", video.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Length", Integer.toString(videoLength)))
                .andExpect(content().bytes(new byte[0]));
    }

    @Test
    void cosObjectKeysKeepValidatedFileExtensions() {
        String id = "e43fc0c1-bd1d-40b5-8d4c-2b3eb6508d29";
        assertThat(FileStore.objectKey(id, "mp4")).isEqualTo(id + ".mp4");
        assertThat(FileStore.objectKey(id, "")).isEqualTo(id);
    }

    @Test
    void filesRequirePermissionAndValidateTypes() throws Exception {
        MockMultipartFile image = new MockMultipartFile("file", "image.png", "image/png",
                new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1});
        FileStore.Stored stored = files.save(image, "image");
        assertThat(stored.key()).matches("[0-9a-f-]{36}");
        FileStore.Stored mislabeledImage = files.save(new MockMultipartFile("file", "image.jpg", "image/jpeg",
                new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1}), "image");
        assertThat(mislabeledImage.type()).isEqualTo("image/png");
        files.delete(mislabeledImage.key());
        Post p = createPost(Review.PENDING, Visibility.PUBLIC);
        p.setFileKey(stored.key());
        p.setFileType(stored.type());
        posts.saveAndFlush(p);
        mvc.perform(get("/posts/{id}/file", p.getId()).with(user("other").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/posts/{id}/file", p.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk());
        assertThatThrownBy(() -> files.save(new MockMultipartFile("file", "bad.png", "image/png",
                "not an image".getBytes()), "image"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> files.load("../secrets")).isInstanceOf(IllegalArgumentException.class);
        Folder folder = new Folder();
        folder.setName("files");
        folders.saveAndFlush(folder);
        ResourceFile r = new ResourceFile();
        r.setFolder(folder);
        r.setName("image.png");
        r.setFileKey(stored.key());
        r.setFileType(stored.type());
        resources.saveAndFlush(r);
        mvc.perform(get("/resources/{id}/file", r.getId()).with(user("other").roles("USER")))
                .andExpect(status().isForbidden());
        r.setVisible(true);
        resources.saveAndFlush(r);
        mvc.perform(get("/resources/{id}/file", r.getId()).with(user("other").roles("USER")))
                .andExpect(status().isOk());
    }

    @Test
    void uploadSizeLimitsAreCategorySpecific() {
        long videoLimit = 5L * 1024 * 1024 * 1024;
        long resourceLimit = 5L * 1024 * 1024 * 1024;
        MockMultipartFile oversizedVideo = new MockMultipartFile("file", "large.mp4", "video/mp4",
                new byte[1]) {
            @Override
            public long getSize() {
                return videoLimit + 1;
            }
        };
        MockMultipartFile oversizedResource = new MockMultipartFile("file", "large.pdf", "application/pdf",
                new byte[1]) {
            @Override
            public long getSize() {
                return resourceLimit + 1;
            }
        };
        assertThatThrownBy(() -> files.save(oversizedVideo, "video"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("5GB");
        assertThatThrownBy(() -> files.save(oversizedResource, "resource"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("5GB");
    }

    @Test
    void installerSignaturesAndPostCategoriesAreValidated() throws Exception {
        MockMultipartFile exe = new MockMultipartFile("file", "setup.EXE", "text/plain", new byte[]{'M', 'Z', 1});
        MockMultipartFile apk = new MockMultipartFile("file", "app.APK", "text/plain", new byte[]{'P', 'K', 3, 4, 1});
        MockMultipartFile emptyZipApk = new MockMultipartFile("file", "empty.apk", "application/octet-stream",
                new byte[]{'P', 'K', 5, 6});
        java.util.List<String> keys = new java.util.ArrayList<>();
        try {
            FileStore.Stored storedExe = files.save(exe, "resource");
            keys.add(storedExe.key());
            FileStore.Stored storedApk = files.save(apk, "resource");
            keys.add(storedApk.key());
            FileStore.Stored storedEmptyApk = files.save(emptyZipApk, "resource");
            keys.add(storedEmptyApk.key());
            assertThat(storedExe.type()).isEqualTo("application/octet-stream");
            assertThat(storedApk.type()).isEqualTo("application/vnd.android.package-archive");
            assertThat(storedEmptyApk.type()).isEqualTo("application/vnd.android.package-archive");
            assertThat(java.nio.file.Files.readAllBytes(files.load(storedExe.key()).getFile().toPath()))
                    .isEqualTo(exe.getBytes());
            assertThat(java.nio.file.Files.readAllBytes(files.load(storedApk.key()).getFile().toPath()))
                    .isEqualTo(apk.getBytes());
            for (MockMultipartFile invalid : new MockMultipartFile[]{
                    new MockMultipartFile("file", "bad.exe", "application/octet-stream", new byte[]{'M'}),
                    new MockMultipartFile("file", "bad.exe", "application/octet-stream", new byte[]{'P', 'K', 3, 4}),
                    new MockMultipartFile("file", "bad.apk", "application/octet-stream", new byte[]{'P', 'K', 3}),
                    new MockMultipartFile("file", "bad.apk", "application/octet-stream", new byte[]{'M', 'Z'}),
                    new MockMultipartFile("file", "bad.zip", "application/zip", new byte[]{'M', 'Z'})}) {
                assertThatThrownBy(() -> files.save(invalid, "resource")).isInstanceOf(IllegalArgumentException.class);
            }
            for (String category : new String[]{"image", "video"}) {
                assertThatThrownBy(() -> files.save(exe, category)).isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> files.save(apk, category)).isInstanceOf(IllegalArgumentException.class);
            }
            MockMultipartFile truncatedMp4 = new MockMultipartFile("file", "truncated.mp4", "video/mp4",
                    new byte[]{0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4});
            assertThatThrownBy(() -> files.save(truncatedMp4, "video"))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            for (String key : keys) {
                files.delete(key);
            }
        }
    }

    @Test
    void installerUploadsRequireAdminAndDownloadsRemainAttachments() throws Exception {
        Folder folder = new Folder();
        folder.setName("installers");
        folders.saveAndFlush(folder);
        MockMultipartFile exe = new MockMultipartFile("file", "setup.exe", "application/octet-stream",
                new byte[]{'M', 'Z', 1});
        MockMultipartFile apk = new MockMultipartFile("file", "app.apk", "application/octet-stream",
                new byte[]{'P', 'K', 3, 4, 1});
        mvc.perform(multipart("/admin/resources").file(exe).with(csrf()).param("folderId", folder.getId().toString()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(multipart("/admin/resources").file(exe).with(user("other").roles("USER")).with(csrf())
                .param("folderId", folder.getId().toString()))
                .andExpect(status().isForbidden());
        mvc.perform(multipart("/admin/resources").file(exe).with(user("adminuser").roles("ADMIN"))
                .param("folderId", folder.getId().toString()))
                .andExpect(status().isForbidden());
        assertThat(resources.findAll()).isEmpty();
        java.util.List<String> keys = new java.util.ArrayList<>();
        try {
            for (MockMultipartFile file : new MockMultipartFile[]{exe, apk}) {
                mvc.perform(multipart("/admin/resources").file(file).with(user("adminuser").roles("ADMIN"))
                        .with(csrf()).param("folderId", folder.getId().toString()))
                        .andExpect(status().is3xxRedirection());
                ResourceFile resource = resources.findAll().stream()
                        .filter(r -> r.getName().equals(file.getOriginalFilename())).findFirst().orElseThrow();
                keys.add(resource.getFileKey());
                assertThat(resource.isVisible()).isTrue();
                mvc.perform(get("/resources?folderId={folderId}", folder.getId())
                        .with(user("other").roles("USER")))
                        .andExpect(status().isOk())
                        .andExpect(content().string(org.hamcrest.Matchers.containsString(file.getOriginalFilename())))
                        .andExpect(content().string(org.hamcrest.Matchers.containsString(
                                "/resources/" + resource.getId() + "/file")));
                mvc.perform(get("/resources/{id}/file", resource.getId()))
                        .andExpect(status().is3xxRedirection());
                mvc.perform(get("/resources/{id}/file", resource.getId()).with(user("adminuser").roles("ADMIN")))
                        .andExpect(status().isOk())
                        .andExpect(header().string("Content-Disposition",
                                org.hamcrest.Matchers.startsWith("attachment;")))
                        .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                        .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                        .andExpect(content().contentType("application/octet-stream"))
                        .andExpect(content().bytes(file.getBytes()));
                mvc.perform(get("/resources/{id}/file", resource.getId()).with(user("other").roles("USER")))
                        .andExpect(status().isOk())
                        .andExpect(header().string("Content-Disposition",
                                org.hamcrest.Matchers.startsWith("attachment;")))
                        .andExpect(content().contentType("application/octet-stream"))
                        .andExpect(content().bytes(file.getBytes()));
            }
            mvc.perform(multipart("/admin/resources")
                    .file(new MockMultipartFile("file", "bad.apk", "application/octet-stream", new byte[]{'M', 'Z'}))
                    .with(user("adminuser").roles("ADMIN")).with(csrf()).param("folderId", folder.getId().toString()))
                    .andExpect(status().isBadRequest());
            assertThat(resources.findAll()).hasSize(2);
        } finally {
            for (String key : keys) {
                files.delete(key);
            }
        }
    }

    @Test
    void contentListsHideInternalStatesAndSupportDescendingSorts() throws Exception {
        Post oldest = createPost(Review.APPROVED, Visibility.PUBLIC);
        oldest.setTitle("第一篇排序测试");
        oldest.setUpdatedAt(java.time.LocalDateTime.now().minusDays(2));
        oldest.setViewCount(30);
        posts.saveAndFlush(oldest);

        Post middle = createPost(Review.APPROVED, Visibility.PUBLIC);
        middle.setTitle("第二篇排序测试");
        middle.setUpdatedAt(java.time.LocalDateTime.now().minusDays(1));
        middle.setViewCount(10);
        posts.saveAndFlush(middle);

        Post newest = createPost(Review.APPROVED, Visibility.PUBLIC);
        newest.setTitle("第三篇排序测试");
        newest.setUpdatedAt(java.time.LocalDateTime.now());
        newest.setViewCount(20);
        posts.saveAndFlush(newest);

        for (User liker : new User[]{author, other, admin}) {
            PostLike like = new PostLike();
            like.setPost(oldest);
            like.setUser(liker);
            postLikes.save(like);
        }
        PostLike middleLike = new PostLike();
        middleLike.setPost(middle);
        middleLike.setUser(other);
        postLikes.save(middleLike);

        String timeSorted = mvc.perform(get("/posts").with(user("other").roles("USER"))
                .param("q", "排序测试").param("sort", "time"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("APPROVED"))))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("PUBLIC"))))
                .andReturn().getResponse().getContentAsString();
        assertThat(timeSorted.indexOf("第三篇排序测试")).isLessThan(timeSorted.indexOf("第二篇排序测试"));

        String likesSorted = mvc.perform(get("/posts").with(user("other").roles("USER"))
                .param("q", "排序测试").param("sort", "likes"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(likesSorted.indexOf("第一篇排序测试")).isLessThan(likesSorted.indexOf("第二篇排序测试"));

        String viewsSorted = mvc.perform(get("/posts").with(user("other").roles("USER"))
                .param("q", "排序测试").param("sort", "views"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(viewsSorted.indexOf("第一篇排序测试")).isLessThan(viewsSorted.indexOf("第三篇排序测试"));
    }

    @Test
    void contentAndResourceWorkflows() throws Exception {
        PlatformGroup group = new PlatformGroup();
        group.setName("测试群组");
        groups.saveAndFlush(group);
        mvc.perform(multipart("/posts/save").with(user("author").roles("USER")).with(csrf()).param("kind", "BLOG")
                .param("title", "奥拉星新篇")
                .param("body", "这是一篇用于验证文章、资源和互动流程的测试正文，长度超过一百个字符，确保文章发布符合正文长度校验，并继续覆盖审核、评论、点赞和浏览等功能。这里补充测试内容。abcdefghijklmnopqrstuvwxyz0123456789")
                .param("visibility", "PUBLIC"))
                .andExpect(status().is3xxRedirection());
        Post blog = posts.findAll().get(0);
        assertThat(jdbc.queryForObject("SELECT group_id FROM posts WHERE id = ?", Long.class, blog.getId()))
                .isEqualTo(group.getId());
        assertThat(blog.getReview()).isEqualTo(Review.PENDING);
        mvc.perform(post("/admin/review/{id}", blog.getId()).with(user("adminuser").roles("ADMIN")).with(csrf())
                .param("approve", "true"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/posts/{id}/comments", blog.getId()).with(user("other").roles("USER")).with(csrf())
                .param("body", "不错"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/posts/{id}/like", blog.getId()).with(user("other").roles("USER")).with(csrf()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/posts/{id}", blog.getId()).with(user("other").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("取消点赞")));
        mvc.perform(post("/posts/{id}/like", blog.getId()).with(user("other").roles("USER")).with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(blog.getViewCount()).isEqualTo(1);
        mvc.perform(get("/dashboard").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("作品总浏览")));
        MockMultipartFile blogImage = new MockMultipartFile("files", "cover.png", "image/png",
                new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1});
        mvc.perform(get("/posts").with(user("other").roles("USER")).param("q", "奥拉星"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("奥拉星新篇")));
        PlatformGroup editedBlogGroup = new PlatformGroup();
        editedBlogGroup.setName("文章编辑群组");
        groups.saveAndFlush(editedBlogGroup);
        var blogSession = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/switch-group").session(blogSession).with(user("author")).with(csrf())
                        .param("groupId", editedBlogGroup.getId().toString()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(multipart("/posts/save").file(blogImage).session(blogSession)
                .with(user("author").roles("USER")).with(csrf())
                .param("id", blog.getId().toString()).param("kind", "BLOG").param("title", "奥拉星新篇")
                .param("body", "这是一篇用于验证文章编辑与资源流程的测试正文，长度超过一百个字符，确保编辑文章时仍然遵守正文不得少于一百字的校验规则。这里继续补充测试内容。")
                .param("visibility", "PUBLIC"))
                .andExpect(status().is3xxRedirection());
        posts.flush();
        assertThat(jdbc.queryForObject("SELECT group_id FROM posts WHERE id = ?", Long.class, blog.getId()))
                .isEqualTo(editedBlogGroup.getId());
        mvc.perform(get("/posts/{id}/edit", blog.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/posts/" + blog.getId() + "/images/0")));
        stubVideoTranscode();
        MockMultipartFile video = new MockMultipartFile("files", "demo.mp4", "video/mp4",
                new byte[]{0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4,
                        0, 0, 0, 9, 'm', 'd', 'a', 't', 5, 0, 0, 0, 8, 'm', 'o', 'o', 'v'});
        Tag videoTag = new Tag();
        videoTag.setName("攻略");
        videoTag = tags.saveAndFlush(videoTag);
        PlatformGroup videoGroup = new PlatformGroup();
        videoGroup.setName("切换后的群组");
        groups.saveAndFlush(videoGroup);
        var groupSession = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/switch-group").session(groupSession).with(user("author")).with(csrf())
                        .param("groupId", videoGroup.getId().toString()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(multipart("/posts/save").file(video).session(groupSession).with(user("author").roles("USER")).with(csrf())
                .param("kind", "VIDEO").param("title", "视频").param("visibility", "PUBLIC")
                .param("tagIds", videoTag.getId().toString()))
                .andExpect(status().is3xxRedirection());
        Post taggedVideo = posts.findAll().stream().filter(post -> post.getKind() == Kind.VIDEO)
                .findFirst().orElseThrow();
        assertThat(taggedVideo.getTags()).extracting(Tag::getName).containsExactly("攻略");
        assertThat(jdbc.queryForObject("SELECT group_id FROM posts WHERE id = ?", Long.class, taggedVideo.getId()))
                .isEqualTo(videoGroup.getId());
        Post videoPost = posts.findAll().stream().filter(post -> post.getKind() == Kind.VIDEO).findFirst().orElseThrow();
        String existingVideoKey = videoPost.getFileKey();
        mvc.perform(get("/posts/{id}/edit", videoPost.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/posts/" + videoPost.getId() + "/file")));
        mvc.perform(multipart("/posts/save").with(user("author").roles("USER")).with(csrf())
                .param("id", videoPost.getId().toString()).param("kind", "VIDEO").param("title", "视频修改")
                .param("visibility", "FRIENDS"))
                .andExpect(status().is3xxRedirection());
        assertThat(videoPost.getFileKey()).isEqualTo(existingVideoKey);
        mvc.perform(post("/admin/review/{id}", videoPost.getId()).with(user("adminuser").roles("ADMIN")).with(csrf())
                .param("approve", "true"))
                .andExpect(status().is3xxRedirection());
        mvc.perform(post("/posts/{id}/comments", videoPost.getId()).with(user("author").roles("USER")).with(csrf())
                .param("body", "视频评论"))
                .andExpect(status().is3xxRedirection());
        assertThat(existingVideoKey).startsWith("video/").endsWith(".mp4");
        assertThat(files.load(existingVideoKey).getFile().getParentFile().getName()).isEqualTo("test-videos");
        mvc.perform(post("/admin/folders").with(user("adminuser").roles("ADMIN")).with(csrf()).param("name", "资源"))
                .andExpect(status().is3xxRedirection());
        Long folderId = folders.findAll().get(0).getId();
        MockMultipartFile pdf = new MockMultipartFile("file", "guide.pdf", "application/pdf", "%PDF-1.4".getBytes());
        mvc.perform(multipart("/admin/resources").file(pdf).with(user("adminuser").roles("ADMIN")).with(csrf())
                .param("folderId", folderId.toString()))
                .andExpect(status().is3xxRedirection());
        ResourceFile resource = resources.findAll().get(0);
        assertThat(resource.isVisible()).isTrue();
        mvc.perform(get("/resources").param("folderId", folderId.toString())
                .with(user("other").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("guide.pdf")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "/resources/" + resource.getId() + "/file")));
        mvc.perform(get("/resources/{id}/file", resource.getId()).with(user("other").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().bytes(pdf.getBytes()));
        mvc.perform(post("/admin/resources/{id}/visibility", resource.getId())
                .with(user("adminuser").roles("ADMIN")).with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(resources.findById(resource.getId()).orElseThrow().isVisible()).isFalse();
        mvc.perform(get("/resources/{id}/file", resource.getId()).with(user("other").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(get("/posts/{id}/edit", blog.getId()).with(user("author").roles("USER")))
                .andExpect(status().isOk());
    }

    @Test
    void deletingAnotherUsersPostIsForbidden() throws Exception {
        Post post = createPost(Review.APPROVED, Visibility.PUBLIC);
        service.toggleLike(other, post.getId());
        service.comment(other, post.getId(), null, "评论");
        mvc.perform(post("/posts/{id}/delete", post.getId()).with(user("other").roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/posts/{id}/delete", post.getId()).with(user("adminuser").roles("ADMIN")).with(csrf()))
                .andExpect(status().isForbidden());
        assertThat(posts.existsById(post.getId())).isTrue();
        assertThat(postLikes.countByPost(post)).isEqualTo(1);
    }

    @Test
    void deletingPostRemovesInteractionsAndFilesOnlyAfterCommit() throws Exception {
        stubVideoTranscode();
        var image = files.save(new MockMultipartFile("file", "image.png", "image/png",
                new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1}), "image");
        var video = files.save(new MockMultipartFile("file", "clip.mp4", "video/mp4",
                new byte[]{0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4,
                        0, 0, 0, 9, 'm', 'd', 'a', 't', 5, 0, 0, 0, 8, 'm', 'o', 'o', 'v'}), "video");
        Post post = createPost(Review.APPROVED, Visibility.PUBLIC);
        post.setKind(Kind.VIDEO);
        post.setFileKey(video.key());
        post.getImageKeys().add(image.key());
        post.getImageTypes().add(image.type());
        post.setOrderedImageLists(java.util.List.of(image.key()), java.util.List.of(image.type()));
        Tag tag = new Tag();
        tag.setName("删除测试标签");
        tags.saveAndFlush(tag);
        post.getTags().add(tag);
        posts.saveAndFlush(post);
        Long id = post.getId();
        Long authorId = author.getId(), otherId = other.getId(), adminId = admin.getId(), tagId = tag.getId();
        service.toggleLike(other, id);
        service.comment(other, id, null, "一级评论");
        Long parentId = comments.findByPostAndParentIsNullOrderByCreatedAtDesc(post).get(0).getId();
        service.comment(author, id, parentId, "回复");
        org.springframework.test.context.transaction.TestTransaction.flagForCommit();
        org.springframework.test.context.transaction.TestTransaction.end();
        try {
            org.springframework.test.context.transaction.TestTransaction.start();
            service.deletePost(author, id);
            posts.flush();
            assertThat(files.load(image.key()).exists()).isTrue();
            assertThat(files.load(video.key()).exists()).isTrue();
            org.springframework.test.context.transaction.TestTransaction.flagForRollback();
            org.springframework.test.context.transaction.TestTransaction.end();
            assertThat(posts.existsById(id)).isTrue();
            assertThat(files.load(image.key()).exists()).isTrue();
            assertThat(files.load(video.key()).exists()).isTrue();

            org.springframework.test.context.transaction.TestTransaction.start();
            mvc.perform(post("/posts/{id}/delete", id).with(user("author").roles("USER")).with(csrf()))
                    .andExpect(header().string("Location", "/works?kind=VIDEO"));
            posts.flush();
            assertThat(files.load(image.key()).exists()).isTrue();
            assertThat(files.load(video.key()).exists()).isTrue();
            org.springframework.test.context.transaction.TestTransaction.flagForCommit();
            org.springframework.test.context.transaction.TestTransaction.end();
            assertThat(posts.existsById(id)).isFalse();
            assertThat(jdbc.queryForObject("select count(*) from post_likes where post_id = ?", Long.class, id)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from comments where post_id = ?", Long.class, id)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from post_tags where post_id = ?", Long.class, id)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from post_images where post_id = ?", Long.class, id)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from post_image_types where post_id = ?", Long.class, id)).isZero();
            assertThatThrownBy(() -> files.load(image.key())).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> files.load(video.key())).isInstanceOf(IllegalArgumentException.class);
        } finally {
            if (org.springframework.test.context.transaction.TestTransaction.isActive()) {
                org.springframework.test.context.transaction.TestTransaction.flagForRollback();
                org.springframework.test.context.transaction.TestTransaction.end();
            }
            if (posts.existsById(id)) service.deletePost(author, id);
            tags.deleteById(tagId);
            users.deleteAllById(java.util.List.of(authorId, otherId, adminId));
            files.delete(image.key());
            files.delete(video.key());
            org.springframework.test.context.transaction.TestTransaction.start();
        }
    }

    @Autowired
    NotificationService notificationService;
    @Autowired
    Repositories.Comments comments;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void missingRecordsReturnFriendlyNotFound() throws Exception {
        mvc.perform(get("/posts/{id}", Long.MAX_VALUE).with(user("author").roles("USER")))
                .andExpect(status().isNotFound()).andExpect(view().name("problem"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("请求的内容不存在。")))
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("NoSuchElementException"))));
        mvc.perform(get("/resources/{id}/file", Long.MAX_VALUE).with(user("author").roles("USER")))
                .andExpect(status().isNotFound()).andExpect(view().name("problem"));
        mvc.perform(post("/friends/{id}/accept", Long.MAX_VALUE).with(user("author").roles("USER")).with(csrf()))
                .andExpect(status().isNotFound()).andExpect(view().name("problem"));
        mvc.perform(post("/admin/review/{id}", Long.MAX_VALUE).with(user("adminuser").roles("ADMIN")).with(csrf())
                .param("approve", "true"))
                .andExpect(status().isNotFound()).andExpect(view().name("problem"));
    }

    @Test
    @org.springframework.test.context.jdbc.Sql(
            statements = {
                    "CREATE TABLE IF NOT EXISTS chronicle_snapshot (id TINYINT PRIMARY KEY, version BIGINT NOT NULL, nodes_json CLOB NOT NULL)",
                    "MERGE INTO chronicle_snapshot (id, version, nodes_json) KEY (id) VALUES (1, 0, '[]')"
            },
            config = @org.springframework.test.context.jdbc.SqlConfig(transactionMode =
                    org.springframework.test.context.jdbc.SqlConfig.TransactionMode.ISOLATED))
    void chroniclePageUsesSharedNavigationAndScopedStaticAssets() throws Exception {
        mvc.perform(get("/chronicle/year").param("year", "2012").with(user("author").roles("USER")))
                .andExpect(status().isNotFound());
        jdbc.update("UPDATE chronicle_snapshot SET nodes_json = ? WHERE id = 1", """
                [
                  {"year":"2012","title":"星际回忆","yabi":"代表角色","description":"节点简介","detail":"第一段详情 <b>原文</b>"},
                  {"year":"2012","title":"同年其他节点","yabi":"","description":"旧节点只有简介"},
                  {"year":"2013","title":"不同年份节点","yabi":"","description":"不应显示"}
                ]
                """);
        String yearPage = mvc.perform(get("/lab/chronicle/year").contextPath("/lab").param("year", "2012")
                        .with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(view().name("chronicle-year"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(yearPage).contains("星际回忆", "代表角色", "节点简介", "第一段详情 &lt;b&gt;原文&lt;/b&gt;",
                "同年其他节点", "旧节点只有简介", "href=\"/lab/chronicle\"").doesNotContain("不同年份节点");
        mvc.perform(get("/chronicle/year").param("year", "2012")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/chronicle").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(view().name("chronicle"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/chronicle/style.css")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/chronicle/app.js")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/chronicle/assets/emblem.png")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("奥拉编年史</a>")));
        mvc.perform(get("/chronicle")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/chronicle/app.js")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/lab/chronicle").contextPath("/lab").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-asset-base=\"/lab/chronicle/\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/lab/chronicle/nodes.js")));
        for (String asset : new String[]{"assets/sky.png", "assets/card.png", "assets/emblem.png", "nodes.js"}) {
            mvc.perform(get("/lab/chronicle/" + asset).contextPath("/lab").with(user("author").roles("USER")))
                    .andExpect(status().isOk());
        }
        mvc.perform(get("/chronicle/nodes.js").with(user("author").roles("USER")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("2015")));
        mvc.perform(get("/chronicle/app.js").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("assetBase")));
        mvc.perform(get("/chronicle").with(user("author").roles("USER")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("id=\"open-editor\""))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"viewport\"")));
        mvc.perform(get("/chronicle").with(user("adminuser").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"open-editor\"")));
        String snapshot = "{\"version\":0,\"nodes\":[]}";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/chronicle/api")
                .with(user("author").roles("USER")).with(csrf()).contentType("application/json").content(snapshot))
                .andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/chronicle/api")
                .with(user("adminuser").roles("ADMIN")).with(csrf()).contentType("application/json").content(snapshot))
                .andExpect(status().isOk());
        mvc.perform(get("/chronicle/style.css").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(".chronicle-page .entry .card{max-width:none;")));
    }

    @Test
    void dashboardRendersDonationDialogAndServesQrCode() throws Exception {
        mvc.perform(get("/lab/dashboard").contextPath("/lab").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(view().name("dashboard"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"donate-open\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("<dialog id=\"donate-dialog\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("aria-labelledby=\"donate-title\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"donate-close\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/lab/images/donate-qrcode.png")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("donateDialog.showModal()")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("donateDialog.close()")));
        byte[] image = new org.springframework.core.io.ClassPathResource("static/images/donate-qrcode.png")
                .getInputStream().readAllBytes();
        mvc.perform(get("/lab/images/donate-qrcode.png").contextPath("/lab").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(image));
    }

    @Test
    void pagesRenderForAuthenticatedUsers() throws Exception {
        createPost(Review.APPROVED, Visibility.PUBLIC);
        for (String path : new String[]{"/dashboard", "/friends", "/posts", "/posts/new", "/resources", "/chronicle"}) {
            mvc.perform(get(path).with(user("author").roles("USER"))).andExpect(status().isOk());
        }
        mvc.perform(get("/").with(user("author").roles("USER")))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/recommended"));
        mvc.perform(get("/admin").with(user("adminuser").roles("ADMIN"))).andExpect(status().isOk());
        mvc.perform(get("/login")).andExpect(status().isOk());
    }

    @Test
    void activityRedeemCodeCanOnlyBeUsedOnce() throws Exception {
        fixActivityDate("2026-12-29");
        String code = service.issueRedeemCode("author", "活动奖励");
        mvc.perform(post("/activities/redeem").with(user("author").roles("USER")).with(csrf())
                        .param("redeemCode", code))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("activityRedeemSuccess", "兑换成功，积分已计入排行榜。"));
        mvc.perform(post("/activities/redeem").with(user("author").roles("USER")).with(csrf())
                        .param("redeemCode", code))
                .andExpect(status().is3xxRedirection())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash()
                        .attribute("activityRedeemError", "该兑换码已使用"));
        assertThat(activityRedeemCodes.findByRedeemCode(code).orElseThrow().getRedeemedAt()).isNotNull();
        com.aola.lab.Model.ActivityScore score = activityScores
                .findByActivityKeyAndUser("双dan活动", author).orElseThrow();
        assertThat(score.getRedeemPoints()).isEqualTo(250L);
        assertThat(score.getTotalPoints()).isEqualTo(250L);
    }

    @Test
    void activityRedeemCodeIsBoundToOwnerAndRejectsReuse() {
        fixActivityDate("2026-12-29");
        String code = service.issueRedeemCode("author", "活动奖励");
        assertThatThrownBy(() -> service.redeemActivityPoints(other, code))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("该兑换码不属于当前登录用户");
        assertThat(activityRedeemCodes.findByRedeemCode(code).orElseThrow().getRedeemedAt()).isNull();
        assertThat(service.redeemActivityPoints(author, code)).isEqualTo(250L);
        assertThatThrownBy(() -> service.redeemActivityPoints(author, code))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("该兑换码已使用");
        assertThat(activityScores.findByActivityKeyAndUser("双dan活动", author).orElseThrow().getTotalPoints())
                .isEqualTo(250L);
    }

    @Test
    void activityRedeemCodeOnlyIssuedOncePerUserAndType() throws Exception {
        fixActivityDate("2026-12-29");
        String first = mvc.perform(get("/api/activity/redeem-code")
                        .param("username", "author").param("type", "AUR"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(first).isNotBlank();
        mvc.perform(get("/api/activity/redeem-code")
                        .param("username", "author").param("type", "AUR"))
                .andExpect(status().isOk())
                .andExpect(content().string(""));
        String anotherType = mvc.perform(get("/api/activity/redeem-code")
                        .param("username", "author").param("type", "BUR"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(anotherType).isNotBlank().isNotEqualTo(first);
        String anotherUser = mvc.perform(get("/api/activity/redeem-code")
                        .param("username", "other").param("type", "AUR"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(anotherUser).isNotBlank().isNotEqualTo(first);
        assertThat(activityRedeemCodes.findAll()).hasSize(3);
    }

    @Test
    void activityNotStartedRejectsRedeemCodeAndRedeem() {
        fixActivityDate("2026-12-29");
        String code = service.issueRedeemCode("author", "活动奖励");
        fixActivityDate("2026-12-27");
        assertThatThrownBy(() -> service.issueRedeemCode("author", "AUR"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("活动未开始，暂不能生成兑换码");
        assertThatThrownBy(() -> service.redeemActivityPoints(author, code))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("活动未开始，暂不能兑换积分");
        assertThat(activityScores.findByActivityKeyAndUser("双dan活动", author)).isEmpty();
    }

    @Test
    void activityPointsNotAwardedBeforeStartDate() {
        fixActivityDate("2026-12-27");
        Post p = createPost(Review.PENDING, Visibility.PUBLIC);
        service.review(p.getId(), true, null);
        assertThat(posts.findById(p.getId()).orElseThrow().getReview()).isEqualTo(Review.APPROVED);
        assertThat(posts.findById(p.getId()).orElseThrow().isActivityPointsAwarded()).isFalse();
        assertThat(activityScores.findByActivityKeyAndUser("双dan活动", author)).isEmpty();
    }

    @Test
    void activityPointsAwardedOnStartDate() {
        fixActivityDate("2026-12-28");
        Post p = createPost(Review.PENDING, Visibility.PUBLIC);
        service.review(p.getId(), true, null);
        assertThat(posts.findById(p.getId()).orElseThrow().isActivityPointsAwarded()).isTrue();
        com.aola.lab.Model.ActivityScore score = activityScores
                .findByActivityKeyAndUser("双dan活动", author).orElseThrow();
        assertThat(score.getGeneralPoints()).isEqualTo(20L);
        assertThat(score.getTotalPoints()).isEqualTo(20L);
    }

    @Test
    void activityTopMatchesWebsiteRankingIncludingZeroPointUsers() throws Exception {
        fixActivityDate("2026-12-28");
        Post p = createPost(Review.PENDING, Visibility.PUBLIC);
        service.review(p.getId(), true, null);

        var expected = service.activityRanking("双dan活动").stream().limit(10)
                .map(score -> new LabService.ActivityRankEntry(score.getUser().getUsername(), score.getPoints()))
                .toList();
        var top = service.activityTop("双dan活动", 10);

        assertThat(top).isEqualTo(expected);
        assertThat(top).extracting(LabService.ActivityRankEntry::username).contains("author", "other");
        assertThat(top).anyMatch(entry -> entry.username().equals("other") && entry.points() == 0L);
        mvc.perform(get("/activities").with(user("author").roles("USER")))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("other")));
    }

    @Test
    void videoUploadRejectsDuplicateMd5() throws Exception {
        stubVideoTranscode();
        PlatformGroup group = new PlatformGroup();
        group.setName("视频去重群组");
        groups.saveAndFlush(group);
        var session = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/switch-group").session(session).with(user("author")).with(csrf())
                        .param("groupId", group.getId().toString()))
                .andExpect(status().is3xxRedirection());
        byte[] videoBytes = {0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4,
                0, 0, 0, 9, 'm', 'd', 'a', 't', 5, 0, 0, 0, 8, 'm', 'o', 'o', 'v'};
        byte[] coverBytes = {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1};
        mvc.perform(multipart("/posts/save")
                        .file(new MockMultipartFile("files", "demo.mp4", "video/mp4", videoBytes))
                        .file(new MockMultipartFile("cover", "cover.png", "image/png", coverBytes))
                        .session(session).with(user("author").roles("USER")).with(csrf())
                        .param("kind", "VIDEO").param("title", "视频一").param("visibility", "PUBLIC"))
                .andExpect(status().is3xxRedirection());
        Post uploaded = posts.findAll().stream().filter(post -> post.getKind() == Kind.VIDEO)
                .findFirst().orElseThrow();
        String expectedMd5 = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("MD5").digest(videoBytes));
        assertThat(uploaded.getFileMd5()).isEqualTo(expectedMd5);

        mvc.perform(multipart("/posts/save")
                        .file(new MockMultipartFile("files", "demo-copy.mp4", "video/mp4", videoBytes))
                        .session(session).with(user("author").roles("USER")).with(csrf())
                        .param("kind", "VIDEO").param("title", "视频二").param("visibility", "PUBLIC"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("该视频已经上传过，请不要重复上传！")));
        assertThat(posts.findAll().stream().filter(post -> post.getKind() == Kind.VIDEO).count()).isEqualTo(1);
        files.delete(uploaded.getFileKey());
        files.delete(uploaded.getCoverKey());
    }

    @Test
    void videoUploadRejectsVideoShorterThan30Seconds() throws Exception {
        stubVideoTranscode();
        org.mockito.Mockito.doReturn(29.0).when(files)
                .probeVideoDurationSeconds(org.mockito.ArgumentMatchers.any(java.nio.file.Path.class));
        PlatformGroup group = new PlatformGroup();
        group.setName("视频时长群组");
        groups.saveAndFlush(group);
        var session = new org.springframework.mock.web.MockHttpSession();
        mvc.perform(post("/switch-group").session(session).with(user("author")).with(csrf())
                        .param("groupId", group.getId().toString()))
                .andExpect(status().is3xxRedirection());
        byte[] videoBytes = {0, 0, 0, 16, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm', 1, 2, 3, 4,
                0, 0, 0, 9, 'm', 'd', 'a', 't', 5, 0, 0, 0, 8, 'm', 'o', 'o', 'v'};
        mvc.perform(multipart("/posts/save")
                        .file(new MockMultipartFile("files", "short.mp4", "video/mp4", videoBytes))
                        .session(session).with(user("author").roles("USER")).with(csrf())
                        .param("kind", "VIDEO").param("title", "短视频").param("visibility", "PUBLIC"))
                .andExpect(status().isBadRequest())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("视频时长不能低于30秒")));
        assertThat(posts.findAll().stream().filter(post -> post.getKind() == Kind.VIDEO)).isEmpty();

        org.mockito.Mockito.doReturn(30.0).when(files)
                .probeVideoDurationSeconds(org.mockito.ArgumentMatchers.any(java.nio.file.Path.class));
        byte[] thirtySecondBytes = java.util.Arrays.copyOf(videoBytes, videoBytes.length);
        thirtySecondBytes[24] = 6;
        byte[] coverBytes = {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 1};
        mvc.perform(multipart("/posts/save")
                        .file(new MockMultipartFile("files", "thirty.mp4", "video/mp4", thirtySecondBytes))
                        .file(new MockMultipartFile("cover", "cover.png", "image/png", coverBytes))
                        .session(session).with(user("author").roles("USER")).with(csrf())
                        .param("kind", "VIDEO").param("title", "三十秒视频").param("visibility", "PUBLIC"))
                .andExpect(status().is3xxRedirection());
        Post uploaded = posts.findAll().stream().filter(post -> post.getKind() == Kind.VIDEO)
                .findFirst().orElseThrow();
        files.delete(uploaded.getFileKey());
        files.delete(uploaded.getCoverKey());
    }
}
