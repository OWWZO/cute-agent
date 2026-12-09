package org.wwz.ai.domain.agent.rag.model.query;

/** 问数执行的协议无关进度回调。 */
@FunctionalInterface
public interface DataQueryProgressListener {

    DataQueryProgressListener NOOP = progress -> {
    };

    void onProgress(DataQueryProgress progress);
}
