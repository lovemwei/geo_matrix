package cn.itence.geo.graphics;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import cn.itence.geo.common.error.BusinessException;
import cn.itence.geo.common.error.ErrorCode;

/**
 * 模板布局：背景色与最多 6 个文本槽位（设计文档 §4、§7）。
 * 槽位用相对坐标（0～1）描述，渲染时按画布尺寸换算，同一布局可复用在不同分辨率。
 */
public final class TemplateLayout {

    public static final Set<String> FIELDS = Set.of("TITLE", "DESCRIPTION", "BRAND");
    private static final Set<String> ALIGNS = Set.of("LEFT", "CENTER", "RIGHT");
    private static final Set<String> WEIGHTS = Set.of("NORMAL", "BOLD");
    private static final String HEX = "^#[0-9A-Fa-f]{6}$";

    private TemplateLayout() {
    }

    public record Slot(String field, double x, double y, double width, int fontSize, String color,
                       String align, String weight, int maxLines, double lineSpacing) {
    }

    public record Layout(String background, List<Slot> slots) {
    }

    /** 新建模板的默认布局：标题 + 描述 + 品牌三行。 */
    public static Layout defaults() {
        return new Layout("#23694F", List.of(
                new Slot("TITLE", 0.08, 0.12, 0.84, 64, "#FFFFFF", "LEFT", "BOLD", 3, 1.25),
                new Slot("DESCRIPTION", 0.08, 0.52, 0.84, 26, "#E6F2EC", "LEFT", "NORMAL", 4, 1.4),
                new Slot("BRAND", 0.08, 0.9, 0.84, 22, "#FFFFFF", "LEFT", "NORMAL", 1, 1.2)));
    }

    /** 解析并校验接口传入的布局；字段缺失或越界统一返回 400。 */
    public static Layout parse(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw invalid("布局需为 JSON 对象");
        }
        String background = text(node, "background");
        if (background == null) {
            background = "#23694F";
        }
        requireColor(background, "背景色");
        JsonNode slotsNode = node.get("slots");
        if (slotsNode == null || !slotsNode.isArray()) {
            throw invalid("布局需包含 slots 数组");
        }
        if (slotsNode.isEmpty() || slotsNode.size() > 6) {
            throw invalid("文本槽位需为 1～6 个");
        }
        List<Slot> slots = new ArrayList<>();
        Set<String> fields = new HashSet<>();
        for (JsonNode item : slotsNode) {
            if (!item.isObject()) {
                throw invalid("槽位需为 JSON 对象");
            }
            String field = text(item, "field");
            if (field == null || !FIELDS.contains(field.trim().toUpperCase(Locale.ROOT))) {
                throw invalid("槽位字段仅支持 TITLE、DESCRIPTION、BRAND");
            }
            field = field.trim().toUpperCase(Locale.ROOT);
            if (!fields.add(field)) {
                throw invalid("同一字段只能配置一个槽位: " + field);
            }
            double x = number(item, "x", 0.08);
            double y = number(item, "y", 0.12);
            double width = number(item, "width", 0.84);
            int fontSize = integer(item, "fontSize", 32);
            String color = text(item, "color");
            color = color == null ? "#FFFFFF" : color;
            String align = text(item, "align");
            align = align == null ? "LEFT" : align.trim().toUpperCase(Locale.ROOT);
            String weight = text(item, "weight");
            weight = weight == null ? "NORMAL" : weight.trim().toUpperCase(Locale.ROOT);
            int maxLines = integer(item, "maxLines", 3);
            double lineSpacing = number(item, "lineSpacing", 1.25);

            if (x < 0 || x > 0.95) {
                throw invalid("槽位 x 需在 0～0.95 之间");
            }
            if (y < 0 || y > 0.98) {
                throw invalid("槽位 y 需在 0～0.98 之间");
            }
            if (width < 0.05 || width > 1 || x + width > 1.001) {
                throw invalid("槽位宽度需在 0.05～1 之间且不能超出画布");
            }
            if (fontSize < 8 || fontSize > 160) {
                throw invalid("字号需在 8～160 之间");
            }
            requireColor(color, "文字颜色");
            if (!ALIGNS.contains(align)) {
                throw invalid("对齐方式仅支持 LEFT、CENTER、RIGHT");
            }
            if (!WEIGHTS.contains(weight)) {
                throw invalid("字重仅支持 NORMAL、BOLD");
            }
            if (maxLines < 1 || maxLines > 8) {
                throw invalid("最大行数需在 1～8 之间");
            }
            if (lineSpacing < 1.0 || lineSpacing > 2.5) {
                throw invalid("行距需在 1.0～2.5 之间");
            }
            slots.add(new Slot(field, x, y, width, fontSize, color.toUpperCase(Locale.ROOT), align, weight,
                    maxLines, lineSpacing));
        }
        return new Layout(background.toUpperCase(Locale.ROOT), List.copyOf(slots));
    }

    /** 归一化后回写 JSON，入库前统一大小写与默认值。 */
    public static ObjectNode toJson(Layout layout) {
        ObjectNode root = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        root.put("background", layout.background());
        ArrayNode slots = root.putArray("slots");
        for (Slot slot : layout.slots()) {
            ObjectNode item = slots.addObject();
            item.put("field", slot.field());
            item.put("x", slot.x());
            item.put("y", slot.y());
            item.put("width", slot.width());
            item.put("fontSize", slot.fontSize());
            item.put("color", slot.color());
            item.put("align", slot.align());
            item.put("weight", slot.weight());
            item.put("maxLines", slot.maxLines());
            item.put("lineSpacing", slot.lineSpacing());
        }
        return root;
    }

    public static Layout fromJson(JsonNode node) {
        return parse(node);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static double number(JsonNode node, String field, double fallback) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        if (!value.isNumber()) {
            throw invalid(field + " 需为数字");
        }
        return value.asDouble();
    }

    private static int integer(JsonNode node, String field, int fallback) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return fallback;
        }
        if (!value.isNumber()) {
            throw invalid(field + " 需为数字");
        }
        return value.asInt();
    }

    private static void requireColor(String value, String label) {
        if (value == null || !value.matches(HEX)) {
            throw invalid(label + "需为 #RRGGBB 形式");
        }
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_FAILED, message);
    }
}
