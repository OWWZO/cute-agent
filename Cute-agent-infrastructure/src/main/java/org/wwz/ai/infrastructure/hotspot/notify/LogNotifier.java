package org.wwz.ai.infrastructure.hotspot.notify;

import com.alibaba.fastjson.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.types.hotspot.enums.NotifyKind;

@Component
public class LogNotifier implements HotspotNotifier {

    private static final Logger log = LoggerFactory.getLogger(LogNotifier.class);

    @Override
    public NotifyKind kind() {
        return NotifyKind.LOG;
    }

    @Override
    public boolean enabled() {
        return true;
    }

    @Override
    public Result send(String configRef, String targetKey, Object payload) {
        log.info("Hotspot notify target={} payload={}", targetKey, JSON.toJSONString(payload));
        return new Result(Status.SENT, "logged");
    }
}
