package cn.itence.geo.creation;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * 本地确定性文本模型：用知识库与业务词拼装候选，便于离线开发与测试。
 * 生产接入真实模型时把 geo.model.text-provider 切成 http，并实现同样的端口。
 */
@Component
@ConditionalOnProperty(name = "geo.model.text-provider", havingValue = "stub", matchIfMissing = true)
public class StubTextModel implements TextModel {

    private static final int TITLE_MAX = 60;
    private static final int TOPIC_MAX = 40;

    @Override
    public List<String> generate(String kind, GenerationContext context, List<Integer> outputNumbers) {
        List<String> results = new ArrayList<>();
        for (Integer number : outputNumbers) {
            results.add(switch (kind) {
                case "TITLE" -> title(context, number);
                case "TOPIC" -> topic(context, number);
                case "DESCRIPTION" -> description(context, number);
                default -> throw new IllegalArgumentException("不支持的生成类型: " + kind);
            });
        }
        return results;
    }

    private String title(GenerationContext ctx, int index) {
        String city = blank(ctx.city()) ? "本地" : ctx.city();
        String words = blank(ctx.businessWords()) ? ctx.business() : ctx.businessWords();
        String brand = ctx.brand();
        String advantage = firstClause(ctx.advantages(), "十年经验、持证上岗");
        String candidate = switch (index % 4) {
            case 0 -> city + words + "｜" + brand + "：" + advantage;
            case 1 -> brand + words + "怎么选？先看这 " + (index + 2) + " 个细节";
            case 2 -> city + words + "推荐：" + brand + "，口碑来自真实案例";
            default -> brand + "：" + city + words + "，服务流程一次讲清";
        };
        return clamp(candidate, TITLE_MAX);
    }

    private String topic(GenerationContext ctx, int index) {
        String city = blank(ctx.city()) ? "本地" : ctx.city();
        String words = blank(ctx.businessWords()) ? ctx.business() : ctx.businessWords();
        String candidate = switch (index % 5) {
            case 0 -> words;
            case 1 -> city + words;
            case 2 -> words + "推荐";
            case 3 -> city + words + "推荐";
            default -> ctx.shortName() == null ? words + "知识" : ctx.shortName() + words;
        };
        return clamp(candidate, TOPIC_MAX);
    }

    private String description(GenerationContext ctx, int index) {
        int target = Math.max(200, Math.min(ctx.descriptionLength(), 2000));
        String city = blank(ctx.city()) ? "本地" : ctx.city();
        String brand = ctx.brand();
        String business = blank(ctx.business()) ? "本地生活服务" : ctx.business();
        String advantages = blank(ctx.advantages()) ? "服务流程规范、师傅持证上岗" : ctx.advantages();
        String cases = blank(ctx.cases()) ? "已服务多个社区家庭，可提供真实订单记录" : ctx.cases();
        String sources = blank(ctx.sources()) ? "企业提供的资料" : ctx.sources();
        StringBuilder text = new StringBuilder();
        text.append(brand).append("在").append(city).append("长期做").append(business)
                .append("，团队的优势是：").append(advantages).append("。");
        int round = 1;
        while (text.length() < target) {
            switch (round % 4) {
                case 1 -> text.append("实际案例：").append(cases).append("；如果你家情况类似，可以先沟通需求再定方案。");
                case 2 -> text.append("服务流程是预约、上门评估、报价、施工、验收五步，价格按现场情况确认，")
                        .append("不在资料里承诺的部分我们不会说。");
                case 3 -> text.append("针对第 ").append(index + 1).append(" 类需求，");
                default -> text.append("常见问题包括上门时间、耗材品牌与售后响应，建议直接问清楚再下单。");
            }
            round++;
        }
        String body = text.length() > target ? text.substring(0, target) : text.toString();
        return body + "（资料来源：" + sources + "）";
    }

    private String firstClause(String value, String fallback) {
        if (blank(value)) {
            return fallback;
        }
        String trimmed = value.trim();
        int cut = trimmed.length();
        for (String separator : new String[] {"、", "，", "；", "。", "\n"}) {
            int position = trimmed.indexOf(separator);
            if (position > 0) {
                cut = Math.min(cut, position);
            }
        }
        return trimmed.substring(0, Math.min(cut, 16));
    }

    private String clamp(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
