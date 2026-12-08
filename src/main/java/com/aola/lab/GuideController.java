package com.aola.lab;

import com.aola.lab.Model.User;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class GuideController {
    private static final long MAX_VERSION = 9007199254740991L;
    private static final Set<String> NODE_FIELDS = Set.of("id", "parentId", "title", "blocks");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final FileStore files;
    private final LabService service;
    private final Repositories.Groups groups;

    GuideController(JdbcTemplate jdbc, ObjectMapper mapper, FileStore files, LabService service,
            Repositories.Groups groups) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.files = files;
        this.service = service;
        this.groups = groups;
    }

    record Snapshot(long version, JsonNode nodes) {}
    record ImageMetadata(String fileKey, String mimeType) {}

    @GetMapping("/guides")
    public String page(Authentication auth, Model model, HttpSession session) {
        User currentUser = auth == null || !auth.isAuthenticated() || auth.getName().equals("anonymousUser")
                ? null : service.user(auth.getName());
        model.addAttribute("currentUser", currentUser);
        var allGroups = groups.findAll();
        Long groupId = session == null ? null : (Long) session.getAttribute("currentGroupId");
        model.addAttribute("allGroups", allGroups);
        model.addAttribute("currentGroup", allGroups.stream()
                .filter(group -> group.getId().equals(groupId))
                .findFirst()
                .orElse(allGroups.isEmpty() ? null : allGroups.get(0)));
        return "guides";
    }

    @ResponseBody
    @GetMapping("/guides/api")
    public Snapshot get(HttpSession session) {
        Long groupId = getGroupId(session);
        Snapshot snapshot = readSnapshot(groupId);
        return snapshot == null ? createSnapshot(groupId) : snapshot;
    }

    private Snapshot readSnapshot(Long groupId) {
        return jdbc.query("SELECT version, nodes_json FROM guide_snapshot WHERE group_id = ?", rs -> {
            if (!rs.next()) return null;
            try {
                return new Snapshot(rs.getLong(1), mapper.readTree(rs.getString(2)));
            } catch (IOException ex) {
                throw new IllegalStateException("攻略数据损坏", ex);
            }
        }, groupId);
    }

    private Snapshot createSnapshot(Long groupId) {
        jdbc.update("INSERT INTO guide_snapshot (version, nodes_json, group_id) VALUES (0, '[]', ?)", groupId);
        return new Snapshot(0L, mapper.createArrayNode());
    }

    @ResponseBody
    @PutMapping("/guides/api/directory")
    public Snapshot saveDirectory(@RequestBody JsonNode body, HttpSession session) throws JsonProcessingException {
        long version = requestVersion(body, "nodes");
        JsonNode directory = body.path("nodes");
        if (!directory.isArray() || directory.size() > 200) {
            throw badRequest("攻略目录格式无效");
        }
        Long groupId = getGroupId(session);
        Snapshot current = readForUpdate(groupId, version);
        Map<String, JsonNode> savedBlocks = new HashMap<>();
        current.nodes().forEach(node -> savedBlocks.put(node.path("id").asText(), node.path("blocks")));

        ArrayNode nodes = mapper.createArrayNode();
        for (JsonNode item : directory) {
            if (!item.isObject() || item.size() != 3 || !item.has("id") || !item.has("parentId") || !item.has("title")) {
                throw badRequest("攻略目录只能提交 ID、父目录和标题");
            }
            var node = nodes.addObject();
            node.set("id", item.get("id"));
            node.set("parentId", item.get("parentId"));
            node.set("title", item.get("title"));
            node.set("blocks", savedBlocks.getOrDefault(item.path("id").asText(), mapper.createArrayNode()));
        }
        validateDirectory(nodes);
        return writeSnapshot(groupId, version, nodes);
    }

    @ResponseBody
    @PutMapping("/guides/api/content/{id}")
    public Snapshot saveContent(@PathVariable String id, @RequestBody JsonNode body, HttpSession session)
            throws JsonProcessingException {
        long version = requestVersion(body, "blocks");
        JsonNode blocks = body.path("blocks");
        if (!isUuid(id) || !blocks.isArray() || blocks.size() > 200) {
            throw badRequest("攻略内容格式无效");
        }
        Long groupId = getGroupId(session);
        Snapshot current = readForUpdate(groupId, version);
        for (JsonNode node : current.nodes()) {
            if (id.equals(node.path("id").asText())) {
                validateBlocks(blocks);
                ((com.fasterxml.jackson.databind.node.ObjectNode) node).set("blocks", blocks);
                return writeSnapshot(groupId, version, current.nodes());
            }
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "攻略目录不存在，请先保存目录");
    }

    private long requestVersion(JsonNode body, String payloadField) {
        JsonNode version = body.path("version");
        if (!body.isObject() || body.size() != 2 || !body.has(payloadField)
                || !version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 0 || version.longValue() >= MAX_VERSION) {
            throw badRequest("攻略数据无效");
        }
        return version.longValue();
    }

    private Snapshot readForUpdate(Long groupId, long version) {
        Snapshot current = readSnapshot(groupId);
        if (current == null || current.version() != version) {
            throw versionConflict();
        }
        return current;
    }

    private Snapshot writeSnapshot(Long groupId, long version, JsonNode nodes) throws JsonProcessingException {
        int updated = jdbc.update(
                "UPDATE guide_snapshot SET nodes_json = ?, version = version + 1 WHERE group_id = ? AND version = ?",
                mapper.writeValueAsString(nodes), groupId, version);
        if (updated == 0) {
            throw versionConflict();
        }
        return new Snapshot(version + 1, nodes);
    }

    private static ResponseStatusException versionConflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "攻略版本已变更，请刷新后重试");
    }

    private Long getGroupId(HttpSession session) {
        Long gid = session == null ? null : (Long) session.getAttribute("currentGroupId");
        if (gid != null) return gid;
        // Fall back to first group
        var list = groups.findAll();
        if (!list.isEmpty()) {
            Long firstId = list.get(0).getId();
            if (session != null) session.setAttribute("currentGroupId", firstId);
            return firstId;
        }
        return null;
    }

    private void validateDirectory(ArrayNode nodes) {
        Map<String, JsonNode> byId = new HashMap<>();
        for (JsonNode node : nodes) {
            if (!node.isObject() || node.size() != NODE_FIELDS.size()) throw badRequest("攻略目录格式无效");
            for (String field : NODE_FIELDS) if (!node.has(field)) throw badRequest("攻略目录格式无效");
            if (!node.get("id").isTextual() || !isUuid(node.get("id").textValue())
                    || !(node.get("parentId").isNull() || node.get("parentId").isTextual())
                    || !node.get("title").isTextual() || node.get("title").textValue().isBlank()
                    || node.get("title").textValue().length() > 100) {
                throw badRequest("攻略目录格式无效");
            }
            if (byId.putIfAbsent(node.get("id").textValue(), node) != null) {
                throw badRequest("攻略目录包含重复 ID");
            }
        }
        for (JsonNode node : nodes) {
            JsonNode parentId = node.get("parentId");
            if (!parentId.isNull()) {
                JsonNode parent = byId.get(parentId.textValue());
                if (parent == null) throw badRequest("攻略子目录的父目录不存在");
                if (!parent.get("parentId").isNull()) throw badRequest("攻略最多支持两级目录");
            }
        }
    }

    private void validateBlocks(JsonNode blocks) {
        if (!blocks.isArray() || blocks.size() > 200) {
            throw badRequest("攻略内容格式无效");
        }
        Set<String> imageIds = new HashSet<>();
        for (JsonNode block : blocks) {
            validateBlock(block, imageIds);
        }
        for (String imageId : imageIds) {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM guide_images WHERE id = ?", Integer.class, imageId) == 0) {
                throw badRequest("攻略引用了未登记的图片");
            }
        }
    }

    private static final Set<String> IMAGE_FIELDS = Set.of("type", "imageId", "width", "alt", "caption");
    private static final Set<String> CODE_FIELDS = Set.of("type", "text", "language");
    private static final Set<String> TEXT_EXTRA_FIELDS = Set.of("boldRanges", "fontSize");
    private static final Set<String> VALID_FONT_SIZES = Set.of("small", "normal", "large");

    private void validateBlock(JsonNode block, Set<String> imageIds) {
        if (!block.isObject() || !block.has("type") || !block.get("type").isTextual()) throw badRequest("攻略内容格式无效");
        String type = block.get("type").textValue();
        switch (type) {
            case "image" -> validateImageBlock(block, imageIds);
            case "code" -> validateCodeBlock(block);
            case "paragraph", "heading", "note" -> validateTextBlock(block);
            case "markdown" -> {
                JsonNode text = block.get("text");
                if (block.size() != 2 || text == null || !text.isTextual() || text.textValue().length() > 200000) {
                    throw badRequest("攻略 Markdown 格式无效或内容超过 200000 字符");
                }
            }
            default -> throw badRequest("攻略内容类型无效");
        }
    }

    private void validateImageBlock(JsonNode block, Set<String> imageIds) {
        if (!Set.of(3, 4, 5).contains(block.size()) || !block.has("imageId") || !block.get("imageId").isTextual()
                || !isUuid(block.get("imageId").textValue()) || !block.has("width")
                || !block.get("width").isIntegralNumber() || !block.get("width").canConvertToInt()
                || block.get("width").intValue() < 15 || block.get("width").intValue() > 100
                || (block.has("alt") && (!block.get("alt").isTextual() || block.get("alt").textValue().length() > 200))
                || (block.has("caption") && (!block.get("caption").isTextual() || block.get("caption").textValue().length() > 200)))
            throw badRequest("攻略图片格式无效");
        for (var field : block.properties()) if (!IMAGE_FIELDS.contains(field.getKey()))
            throw badRequest("攻略图片格式无效");
        imageIds.add(block.get("imageId").textValue());
    }

    private void validateCodeBlock(JsonNode block) {
        if (block.size() != 3 || !block.has("text") || !block.get("text").isTextual()
                || block.get("text").textValue().length() > 50000
                || !block.has("language") || !block.get("language").isTextual()
                || block.get("language").textValue().length() > 30)
            throw badRequest("攻略代码块格式无效");
        for (var field : block.properties()) if (!CODE_FIELDS.contains(field.getKey()))
            throw badRequest("攻略代码块格式无效");
    }

    private void validateTextBlock(JsonNode block) {
        if (!block.has("text") || !block.get("text").isTextual()
                || block.get("text").textValue().length() > 10000)
            throw badRequest("攻略文字格式无效");
        int expectedFields = 2; // type + text
        if (block.has("boldRanges")) {
            expectedFields++;
            JsonNode ranges = block.get("boldRanges");
            if (!ranges.isArray() || ranges.size() > 200) throw badRequest("攻略加粗范围无效");
            int textLen = block.get("text").textValue().length();
            for (JsonNode r : ranges) {
                if (!r.isArray() || r.size() != 2 || !r.get(0).isIntegralNumber() || !r.get(1).isIntegralNumber()
                        || r.get(0).intValue() < 0 || r.get(1).intValue() <= r.get(0).intValue()
                        || r.get(1).intValue() > textLen)
                    throw badRequest("攻略加粗范围无效");
            }
        }
        if (block.has("fontSize")) {
            expectedFields++;
            if (!block.get("fontSize").isTextual() || !VALID_FONT_SIZES.contains(block.get("fontSize").textValue()))
                throw badRequest("攻略字号无效，仅支持 small / normal / large");
        }
        if (block.size() != expectedFields) throw badRequest("攻略文字格式无效");
        for (var field : block.properties()) {
            if (!TEXT_EXTRA_FIELDS.contains(field.getKey()) && !"type".equals(field.getKey()) && !"text".equals(field.getKey()))
                throw badRequest("攻略文字格式无效");
        }
    }

    @ResponseBody
    @PostMapping("/guides/api/images")
    public Map<String, String> upload(@RequestParam("file") MultipartFile file) throws IOException {
        FileStore.Stored saved = files.save(file, "cover");
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO guide_images (id, file_key, mime_type) VALUES (?, ?, ?)", id, saved.key(), saved.type());
        } catch (RuntimeException ex) {
            try { files.delete(saved.key()); } catch (IOException cleanup) { ex.addSuppressed(cleanup); }
            throw ex;
        }
        return Map.of("id", id);
    }

    @ResponseBody
    @GetMapping("/guides/images/{id}")
    public ResponseEntity<Resource> image(@PathVariable String id) {
        if (!isUuid(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "图片不存在");
        ImageMetadata metadata = jdbc.query("SELECT file_key, mime_type FROM guide_images WHERE id = ?", rs ->
                rs.next() ? new ImageMetadata(rs.getString(1), rs.getString(2)) : null, id);
        if (metadata == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "图片不存在");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .contentType(MediaType.parseMediaType(metadata.mimeType()))
                .body(files.load(metadata.fileKey()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    @ResponseBody
    public ResponseEntity<Map<String, String>> statusError(ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("message", ex.getReason() == null ? "请求失败" : ex.getReason()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseBody
    public ResponseEntity<Map<String, String>> validationError(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage() == null ? "请求数据无效" : ex.getMessage()));
    }

    private static boolean isUuid(String value) {
        try { return UUID.fromString(value).toString().equals(value); }
        catch (IllegalArgumentException ex) { return false; }
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
