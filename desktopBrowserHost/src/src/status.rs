//! The status of the host's connection to the app, as the extension sees it.
use keyguard_cli_protocol::{browser::Status, errors::error_code};
use serde_json::Value;

/// Reads the agent's answer to the `browser` frame: `Ok` once the stream is
/// open, or the status that the refusal stands for.
pub(crate) fn opened(answer: &[u8]) -> Result<(), Status> {
    let Ok(answer) = serde_json::from_slice::<Value>(answer) else {
        return Err(Status::AppUnavailable);
    };
    match answer.get("ok").and_then(Value::as_bool) {
        Some(true) => return Ok(()),
        Some(false) => {}
        // Not an answer of the agent: its error code means nothing.
        None => return Err(Status::AppUnavailable),
    }
    Err(Status::of_refusal(error_code(&answer)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn answer(value: Value) -> Result<(), Status> {
        opened(&serde_json::to_vec(&value).unwrap())
    }

    #[test]
    fn only_ok_opens_the_stream() {
        assert_eq!(answer(json!({"ok":true})), Ok(()));
        for value in [
            json!({"ok":false}),
            json!({"ok":"true"}),
            json!({}),
            // A known code, but not in a refusal.
            json!({"error":"update_required"}),
            json!({"ok":"false","error":"update_required"}),
            json!([]),
        ] {
            assert_eq!(
                answer(value.clone()),
                Err(Status::AppUnavailable),
                "{value}"
            );
        }
        assert_eq!(opened(b"not json"), Err(Status::AppUnavailable));
    }

    #[test]
    fn refusals_map_to_statuses() {
        // The codes, see `Status::of_refusal`.
        assert_eq!(
            answer(json!({"ok":false,"error":"integration_disabled"})),
            Err(Status::IntegrationDisabled)
        );
        assert_eq!(
            answer(json!({"ok":false,"error":"unavailable"})),
            Err(Status::AppUnavailable)
        );
    }
}
