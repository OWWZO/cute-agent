package org.wwz.ai.trigger.http.agent;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.agent.authorization.SessionOwnershipDeniedException;
import org.wwz.ai.application.agent.file.WorkspaceFileWatchApplicationService;
import org.wwz.ai.types.agent.user.UserRequestContext;
import org.wwz.ai.types.enums.ResponseCode;

/**
 * 工作区目录 watcher 注册面。事件复用 canonical /rows/stream 的 notice 通道。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/workspace/watch")
public class AgentWorkspaceWatchController {

    @Resource
    private WorkspaceFileWatchApplicationService workspaceFileWatchApplicationService;

    @PostMapping
    public Response<WatchRespVO> watch(@RequestBody WatchReqVO request) {
        try {
            if (request == null || request.getSessionId() == null
                    || request.getSessionId().isBlank()) {
                throw new IllegalArgumentException("sessionId 不能为空");
            }
            WorkspaceFileWatchApplicationService.WorkspaceWatchRegistration registration =
                    workspaceFileWatchApplicationService.register(
                            UserRequestContext.requireUserId(),
                            request.getSessionId(),
                            request.getPath(),
                            request.getRecursive());
            return Response.<WatchRespVO>builder()
                    .code(ResponseCode.SUCCESS.getCode())
                    .info(ResponseCode.SUCCESS.getInfo())
                    .data(WatchRespVO.builder()
                            .watchId(registration.watchId())
                            .providerId(registration.providerId())
                            .rootSessionId(registration.rootSessionId())
                            .dirPath(registration.dirPath())
                            .recursive(registration.recursive())
                            .build())
                    .build();
        } catch (SessionOwnershipDeniedException e) {
            return Response.<WatchRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        } catch (Exception e) {
            log.warn("workspace watch register failed sessionId={} path={}: {}",
                    request == null ? null : request.getSessionId(),
                    request == null ? null : request.getPath(),
                    e.getMessage());
            return Response.<WatchRespVO>builder()
                    .code(ResponseCode.UN_ERROR.getCode())
                    .info(e.getMessage())
                    .build();
        }
    }

    @DeleteMapping("/{watchId}")
    public ResponseEntity<Response<Void>> unwatch(@PathVariable("watchId") String watchId) {
        try {
            boolean removed = workspaceFileWatchApplicationService.unwatch(
                    UserRequestContext.requireUserId(), watchId);
            if (!removed) {
                return ResponseEntity.status(404)
                        .body(Response.<Void>builder()
                                .code(ResponseCode.UN_ERROR.getCode())
                                .info("工作区监听不存在")
                                .build());
            }
            return ResponseEntity.noContent().build();
        } catch (SessionOwnershipDeniedException e) {
            return ResponseEntity.status(403)
                    .body(Response.<Void>builder()
                            .code(ResponseCode.UN_ERROR.getCode())
                            .info(e.getMessage())
                            .build());
        } catch (Exception e) {
            log.warn("workspace watch release failed watchId={}: {}", watchId, e.getMessage());
            return ResponseEntity.badRequest()
                    .body(Response.<Void>builder()
                            .code(ResponseCode.UN_ERROR.getCode())
                            .info(e.getMessage())
                            .build());
        }
    }

    @lombok.Data
    public static class WatchReqVO {
        private String sessionId;
        private String path;
        private Boolean recursive;
    }

    @lombok.Data
    @lombok.Builder
    public static class WatchRespVO {
        private String watchId;
        private String providerId;
        private String rootSessionId;
        private String dirPath;
        private boolean recursive;
    }
}
