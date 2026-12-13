package org.wwz.ai.trigger.http.browser.bsk;

import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;

public class BskDialogOperationsTest {

    @Test
    public void dialogChangedIgnoresEventWithoutOperationId() {
        BskDialogOperations operations = new BskDialogOperations();
        JSONObject payload = new JSONObject();
        payload.put("session_id", "session-1");
        payload.put("dialog", new JSONObject());

        Assert.assertFalse(operations.dialogChanged("ext-1", payload));
    }

    @Test
    public void dialogChangedIgnoresEventWithoutSessionId() {
        BskDialogOperations operations = new BskDialogOperations();
        JSONObject payload = new JSONObject();
        payload.put("operation_id", "op-1");
        payload.put("dialog", new JSONObject());

        Assert.assertFalse(operations.dialogChanged("ext-1", payload));
    }

    @Test
    public void dialogChangedIgnoresEventWithoutExtensionConnection() {
        BskDialogOperations operations = new BskDialogOperations();
        JSONObject payload = new JSONObject();
        payload.put("session_id", "session-1");
        payload.put("operation_id", "op-1");
        payload.put("dialog", new JSONObject());

        Assert.assertFalse(operations.dialogChanged(null, payload));
    }
}
