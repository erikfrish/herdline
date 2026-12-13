//! Signing in to one hop: a private key (with its OpenSSH certificate when
//! the host trusts a user CA), or a password, which also answers
//! keyboard-interactive prompts for hosts that offer only that. What the
//! host asks beyond that (a verification code) goes to the person through a
//! [`Prompter`], when there is one.

use super::{AuthPrompt, Hop, Prompter, Question, Verifier};
use crate::{Error, Result};
use russh::{
    client::{AuthResult, Handle, KeyboardInteractiveAuthResponse},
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
    prompter: Option<&Prompter>,
) -> Result<()> {
    let host = hop.address();
    let user = hop.user.clone();
    let signed_in = match &hop.credential {
        Credential::Key {
            private,
            certificate,
        } => {
            let key = Arc::new(decode_secret_key(private, None)?);
            let result = match certificate {
                Some(certificate) => {
                    let certificate = Certificate::from_openssh(certificate)?;
                    session
                        .authenticate_openssh_cert(user.clone(), key, certificate)
                        .await?
                }
                None => {
                    let hash = session.best_supported_rsa_hash().await?.flatten();
                    session
                        .authenticate_publickey(user.clone(), PrivateKeyWithHashAlg::new(key, hash))
                        .await?
                }
            };
            match result {
                AuthResult::Success => SignIn::Accepted,
                // The key was taken and the host wants more, which only a
                // person can give.
                AuthResult::Failure {
                    partial_success: true,
                    ..
                } => match prompter {
                    Some(prompter) => {
                        keyboard_interactive(session, user, None, Some((prompter, index, &host)))
                            .await?
                    }
                    None => SignIn::SecondFactor,
                },
                AuthResult::Failure { .. } => SignIn::Rejected,
            }
        }
        Credential::Password(password) => {
            match session
                .authenticate_password(user.clone(), password.as_str())
                .await?
            {
                AuthResult::Success => SignIn::Accepted,
                // The password was taken and the host wants a second
                // factor: keyboard-interactive would only get the password
                // again as the code, so only a person answers it.
                AuthResult::Failure {
                    partial_success: true,
                    ..
                } => match prompter {
                    Some(prompter) => {
                        keyboard_interactive(session, user, None, Some((prompter, index, &host)))
                            .await?
                    }
                    None => SignIn::SecondFactor,
                },
                AuthResult::Failure { .. } => {
                    let asker = prompter.map(|prompter| (prompter, index, host.as_str()));
                    keyboard_interactive(session, user, Some(password), asker).await?
                }
            }
        }
    };
    match signed_in {
        SignIn::Accepted => Ok(()),
        SignIn::Rejected => Err(Error::AuthRejected { hop: index, host }),
        SignIn::SecondFactor => Err(Error::SecondFactor { hop: index, host }),
    }
}

/// How one hop's sign-in ended.
#[derive(Debug, PartialEq, Eq)]
enum SignIn {
    Accepted,
    /// The host refused the key or password.
    Rejected,
    /// The host asks for more than the app holds: a verification code, a
    /// visible question, a later round.
    SecondFactor,
}

/// Answer the host's password prompt, as `ssh` does for a host whose PAM
/// stack asks for it interactively. Only one hidden prompt, once: a second
/// factor (a code, a visible question, a later round) never gets the
/// password. It goes to the person through `asker` (the prompter, the hop's
/// number and address), or, with none or when they cancel, the sign-in stops
/// with [`SignIn::SecondFactor`].
async fn keyboard_interactive(
    session: &mut Handle<Verifier>,
    user: String,
    password: Option<&Zeroizing<String>>,
    asker: Option<(&Prompter, usize, &str)>,
) -> Result<SignIn> {
    let mut response = session
        .authenticate_keyboard_interactive_start(user, None::<String>)
        .await?;
    let mut answered = false;
    for _ in 0..MAX_ROUNDS {
        match response {
            KeyboardInteractiveAuthResponse::Success => return Ok(SignIn::Accepted),
            KeyboardInteractiveAuthResponse::Failure {
                partial_success: true,
                ..
            } => return Ok(SignIn::SecondFactor),
            KeyboardInteractiveAuthResponse::Failure { .. } => return Ok(SignIn::Rejected),
            KeyboardInteractiveAuthResponse::InfoRequest {
                name,
                instructions,
                prompts,
            } => {
                let known =
                    password.and_then(|password| answers(&prompts, &mut answered, password));
                let Some(answers) = known else {
                    let Some((prompter, hop, host)) = asker else {
                        return Ok(SignIn::SecondFactor);
                    };
                    let asked = AuthPrompt {
                        hop,
                        host: host.to_owned(),
                        name,
                        instructions,
                        prompts: prompts
                            .into_iter()
                            .map(|p| Question {
                                prompt: p.prompt,
                                echo: p.echo,
                            })
                            .collect(),
                    };
                    let Some(replies) = prompter.ask(asked).await else {
                        return Ok(SignIn::SecondFactor);
                    };
                    response = session
                        .authenticate_keyboard_interactive_respond(replies)
                        .await?;
                    continue;
                };
                response = session
                    .authenticate_keyboard_interactive_respond(answers)
                    .await?;
            }
        }
    }
    Ok(SignIn::Rejected)
}

/// What one keyboard-interactive round is answered with: nothing for a
/// round that asks nothing, the password for the first lone hidden prompt
/// that does not ask for a code, and `None` (a second factor) for anything
/// else.
fn answers(
    prompts: &[russh::client::Prompt],
    answered: &mut bool,
    password: &Zeroizing<String>,
) -> Option<Vec<String>> {
    match prompts {
        [] => Some(Vec::new()),
        [prompt] if !prompt.echo && !*answered && !asks_for_code(&prompt.prompt) => {
            *answered = true;
            Some(vec![password.to_string()])
        }
        _ => None,
    }
}

/// Whether a prompt asks for a one-time code (PAM's `Verification code:`,
/// Duo's `Passcode`, an OTP or token), which the password must never answer.
fn asks_for_code(prompt: &str) -> bool {
    let prompt = prompt.to_lowercase();
    ["code", "otp", "token", "verification", "验证码"]
        .iter()
        .any(|word| prompt.contains(word))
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
        // A lone hidden prompt that asks for a code is never the password's.
        for code in ["Verification code: ", "Passcode:", "OTP:", "验证码："] {
            assert_eq!(None, answers(&[prompt(code, false)], &mut fresh, &password));
        }
        assert!(!fresh);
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
