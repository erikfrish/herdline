//! Chat's calls that reach an agent through the host, shared by both
//! backends: the ingress call (send, steer, abort, ask), the OMP control
//! call and the order in which a stop tries the agent's own endpoint before
//! the pane's key. A backend only says where it finds the agent's instance,
//! what it does for an agent without an endpoint, and how it presses a key.

use crate::{
    Error, Result,
    agent::Agent,
    composer::Refusal,
    delivery, hold, ingress,
    reply::NoEndpoint,
    ssh::Exec,
    transcript::BackendSource,
};

pub(crate) trait ChatHost {
    /// The Herdr session this connection speaks to.
    fn session(&self) -> &str;
    /// The boot ID of the daemon run the connection last saw.
    fn boot(&self) -> Option<String>;
    /// Commands on the host, once the connection is up.
    fn exec(&self) -> Option<Exec>;
    /// Run `call` with the source of `pane`'s OMP instance; `None` when the
    /// backend confirmed no instance in it.
    fn with_omp<R>(&self, pane: &str, call: impl FnOnce(BackendSource<'_>) -> R) -> Option<R>;
    /// An ingress call for an agent that is not OMP and not a stop.
    fn other_agent(&self, exec: &Exec, request: ingress::Request) -> Result<String>;
    /// Stop the working agent with a key on the pane.
    fn stop(&self, exec: &Exec, request: &ingress::Request) -> String;
}

/// One call to the pane's OMP ingress endpoint, as JSON; see [`ingress`]. A
/// send is refused while the pane's last PTY delivery is unsettled, as a PTY
/// delivery would be. Blocks on the host.
pub(crate) fn ingress(host: &impl ChatHost, request: ingress::Request) -> Result<String> {
    if request.session != host.session() || host.boot().as_deref() != Some(request.boot.as_str()) {
        return Ok(delivery::refused(Refusal::BootChanged));
    }
    let send = request.op == ingress::Op::Send;
    if send && hold::holds().is_held(&request.target()) {
        return Ok(delivery::refused(Refusal::Unsettled));
    }
    let Some(exec) = host.exec() else {
        // Nothing was sent: a send is refused, the rest have no answer.
        return if send {
            Ok(delivery::refused(Refusal::NotConnected))
        } else {
            Err(Error::NotReady)
        };
    };
    let agent = request.instance.agent;
    if request.op == ingress::Op::Abort && !agent.stops_by_endpoint() {
        // OMP's own abort first, where its endpoint offers one; the pane's
        // key only when nothing went there.
        if agent == Agent::Omp
            && let Some(reply) = host.with_omp(&request.pane, |source| {
                ingress::run(&exec, source, request.clone())
            })
        {
            let reply = reply?;
            if reply.reached() {
                return Ok(reply.into_json());
            }
        }
        return Ok(host.stop(&exec, &request));
    }
    if agent != Agent::Omp {
        return host.other_agent(&exec, request);
    }
    let pane = request.pane.clone();
    match host.with_omp(&pane, |source| ingress::run(&exec, source, request)) {
        Some(reply) => Ok(reply?.into_json()),
        None if send => Ok(delivery::refused(Refusal::InstanceUnknown)),
        None => Ok(NoEndpoint::Unusable {
            reason: "instance_unknown",
        }
        .json()),
    }
}

/// One control call to the pane's OMP ingress endpoint (commands, models,
/// thinking, context), as JSON; see [`ingress::control`]. Blocks on the host.
pub(crate) fn omp_control(host: &impl ChatHost, request: ingress::Control) -> Result<String> {
    if request.session != host.session() || host.boot().as_deref() != Some(request.boot.as_str()) {
        return Ok(ingress::control_failed("boot_changed"));
    }
    let Some(exec) = host.exec() else {
        return Ok(ingress::control_failed("not_connected"));
    };
    let pane = request.pane.clone();
    match host.with_omp(&pane, |source| ingress::control(&exec, source, request)) {
        Some(reply) => reply,
        None => Ok(ingress::control_failed("instance_unknown")),
    }
}
