package cn.itence.geo.creation;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 算粒单价（按业务类型，单位为算粒）。价格版本变更时随请求一起快照。 */
@Component
@ConfigurationProperties(prefix = "geo.grain.prices")
public class GrainProperties {

    private long title = 1;
    private long topic = 1;
    private long description = 2;
    private long image = 10;

    public long priceOf(String type) {
        return switch (type) {
            case "TITLE" -> title;
            case "TOPIC" -> topic;
            case "DESCRIPTION" -> description;
            case "IMAGE" -> image;
            default -> 0L;
        };
    }

    public long getTitle() {
        return title;
    }

    public void setTitle(long title) {
        this.title = title;
    }

    public long getTopic() {
        return topic;
    }

    public void setTopic(long topic) {
        this.topic = topic;
    }

    public long getDescription() {
        return description;
    }

    public void setDescription(long description) {
        this.description = description;
    }

    public long getImage() {
        return image;
    }

    public void setImage(long image) {
        this.image = image;
    }
}
