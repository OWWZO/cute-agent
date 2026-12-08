package org.wwz.ai.domain.agent.rag.model.query;

/** get_data 的协议无关进度回调。 */
@FunctionalInterface
public interface DataQueryProgressListener {

    DataQueryProgressListener NOOP = progress -> {
    };

    void onProgress(DataQueryProgress progress);
}
