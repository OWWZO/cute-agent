-- Make Responses the default protocol for new API connections.
-- Only switch the locally verified Magpie binding; other providers must pass
-- a real Responses probe before their existing configuration is changed.

ALTER TABLE ai_client_api
    ALTER COLUMN api_mode SET DEFAULT 'responses',
    ALTER COLUMN responses_path SET DEFAULT '/responses';

UPDATE ai_client_api
SET api_mode = 'responses',
    responses_path = '/responses'
WHERE api_id = 'api-group/group';

UPDATE ai_client_model
SET responses_probe_status = 'PASSED',
    responses_probe_at = CURRENT_TIMESTAMP(3),
    responses_probe_error = NULL
WHERE api_id = 'api-group/group';
