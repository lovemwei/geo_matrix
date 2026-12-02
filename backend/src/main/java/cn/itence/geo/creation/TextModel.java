package cn.itence.geo.creation;

import java.util.List;

/** 文本生成端口：真实模型与本地确定性替身实现同一契约，切换不改业务代码。 */
public interface TextModel {

    /** 生成上下文：冻结的知识库版本、业务词与区域。 */
    record GenerationContext(String brand, String shortName, String business, String advantages, String cases,
                             String sources, String businessWords, String city, String regionMode,
                             int descriptionLength) {
    }

    /** 按序号生成：序号用于补跑时只补缺失项，同一序号结果稳定。 */
    List<String> generate(String kind, GenerationContext context, List<Integer> outputNumbers);

    default List<String> generate(String kind, GenerationContext context, List<Integer> outputNumbers,
                                  String prompt, String contextPrompt) {
        return generate(kind, context, outputNumbers);
    }
}
