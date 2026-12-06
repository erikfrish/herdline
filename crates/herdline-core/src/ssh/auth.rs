//! Signing in to one hop: a private key (with its OpenSSH certificate when
//! the host trusts a user CA), or a password, which also answers
//! keyboard-interactive prompts for hosts that offer only that.

use super::{Hop, Verifier};
use crate::{Error, Result};
use russh::{
    client::{Handle, KeyboardInteractiveAuthResponse},
    keys::{Certificate, PrivateKeyWithHashAlg, decode_secret_key},
};
use std::sync::Arc;
use zeroize::Zeroizing;

pub enum Credential {
    Key {
        /// OpenSSH private key text, already decrypted.
        private: Zeroizing<String>,
        /// An OpenSSH certificate for that key (`*-cert.pub`).
        certificate: Option<String>,
    },
    Password(Zeroizing<String>),
}

impl std::fmt::Debug for Credential {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(match self {
            Self::Key {
                certificate: None, ..
            } => "Credential::Key(..)",
            Self::Key {
                certificate: Some(_),
                ..
            } => "Credential::Certificate(..)",
            Self::Password(_) => "Credential::Password(..)",
        })
    }
}

/// Keyboard-interactive rounds a password may answer before giving up.
const MAX_ROUNDS: usize = 4;

/// Sign in to `hop`, the route's hop number `index`.
pub(super) async fn authenticate(
    session: &mut Handle<Verifier>,
    hop: &Hop,
    index: usize,
) -> Result<()> {
    let user = hop.user.clone();
    let accepted = match &hop.credential {
        Credential::Key {
            private,
            certificate,
        } => {
            let key = Arc::new(decode_secret_key(private, None)?);
            match certificate {
                Some(certificate) => {
                    let certificate = Certificate::from_openssh(certificate)?;
                    session
                        .authenticate_openssh_cert(user, key, certificate)
                        .await?
                        .success()
                }
                None => {
                    let hash = session.best_supported_rsa_hash().await?.flatten();
                    session
                        .authenticate_publickey(user, PrivateKeyWithHashAlg::new(key, hash))
                        .await?
                        .success()
                }
            }
        }
        Credential::Password(password) => {
            match session
                .authenticate_password(user.clone(), password.as_str())
                .await?
            {
                russh::client::AuthResult::Success => true,
                // The password was taken and the host wants a second
                // factor: keyboard-interactive would only get the password
                // again as the code.
                russh::client::AuthResult::Failure {
                    partial_success: true,
                    ..
                } => false,
                russh::client::AuthResult::Failure { .. } => {
                    keyboard_interactive(session, user, password).await?
                }
            }
        }
    };
    if accepted {
        Ok(())
    } else {
        Err(Error::AuthRejected {
            hop: index,
            host: hop.address(),
        })
    }
}

/// Answer the host's password prompt, as `ssh` does for a host whose PAM
/// stack asks for it interactively. Only one hidden prompt, once: a second
/// factor (a code, a visible question, a later round) never gets the
/// password, and the sign-in fails instead.
async fn keyboard_interactive(
    session: &mut Handle<Verifier>,
    user: String,
    password: &Zeroizing<String>,
) -> Result<bool> {
    let mut response = session
        .authenticate_keyboard_interactive_start(user, None::<String>)
        .await?;
    let mut answered = false;
    for _ in 0..MAX_ROUNDS {
        match response {
            KeyboardInteractiveAuthResponse::Success => return Ok(true),
            KeyboardInteractiveAuthResponse::Failure { .. } => return Ok(false),
            KeyboardInteractiveAuthResponse::InfoRequest { prompts, .. } => {
                let Some(answers) = answers(&prompts, &mut answered, password) else {
                    return Ok(false);
                };
                response = session
                    .authenticate_keyboard_interactive_respond(answers)
                    .await?;
            }
        }
    }
    Ok(false)
}

/// What one keyboard-interactive round is answered with: nothing for a
/// round that asks nothing, the password for the first lone hidden prompt,
/// and `None` (give up) for anything else.
fn answers(
    prompts: &[russh::client::Prompt],
    answered: &mut bool,
    password: &Zeroizing<String>,
) -> Option<Vec<String>> {
    match prompts {
        [] => Some(Vec::new()),
        [prompt] if !prompt.echo && !*answered => {
            *answered = true;
            Some(vec![password.to_string()])
        }
        _ => None,
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;
    use russh::client::Prompt;

    fn prompt(text: &str, echo: bool) -> Prompt {
        Prompt {
            prompt: text.to_owned(),
            echo,
        }
    }

    #[test]
    fn the_password_answers_one_hidden_prompt_once_and_never_a_second_factor() {
        let password = Zeroizing::new("pw".to_owned());
        let mut answered = false;
        assert_eq!(Some(Vec::new()), answers(&[], &mut answered, &password));
        assert_eq!(
            Some(vec!["pw".to_owned()]),
            answers(&[prompt("Password:", false)], &mut answered, &password)
        );
        // The OTP round after it.
        assert_eq!(
            None,
            answers(&[prompt("Code:", false)], &mut answered, &password)
        );
        let mut fresh = false;
        assert_eq!(
            None,
            answers(&[prompt("Code:", true)], &mut fresh, &password)
        );
        assert_eq!(
            None,
            answers(
                &[prompt("Password:", false), prompt("Code:", true)],
                &mut fresh,
                &password
            )
        );
    }
}
