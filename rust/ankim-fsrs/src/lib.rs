//! JNI functions behind `FsrsNative` in `Fsrs.kt`. Any error or panic becomes a Java `RuntimeException`.

use std::fmt;

use fsrs::{
    ComputeParametersInput, ComputeParametersVersion, FSRS, FSRSError, FSRSItem, FSRSReview,
    MemoryState, compute_parameters,
};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JFloatArray, JIntArray, JLongArray, JObject};
use jni::sys::{jfloat, jint};
use jni::{Env, EnvUnowned, jni_mangle};

const DESIRED_RETENTION: f32 = 0.9;
const MILLIS_PER_DAY: f64 = 86_400_000.0;

#[derive(Debug)]
enum Error {
    Jni(jni::errors::Error),
    Fsrs(FSRSError),
}

impl fmt::Display for Error {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Error::Jni(e) => write!(f, "{e}"),
            Error::Fsrs(e) => write!(f, "FSRS: {e}"),
        }
    }
}

impl std::error::Error for Error {}

impl From<jni::errors::Error> for Error {
    fn from(e: jni::errors::Error) -> Self {
        Error::Jni(e)
    }
}

impl From<FSRSError> for Error {
    fn from(e: FSRSError) -> Self {
        Error::Fsrs(e)
    }
}

type Result<T> = std::result::Result<T, Error>;

/// `memory` is empty for a new card. Returns what [`scheduled`] returns.
#[jni_mangle("io.github.asm0dey.ankim.fsrs.FsrsNative")]
pub extern "system" fn next<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    parameters: JFloatArray<'local>,
    memory: JFloatArray<'local>,
    elapsed_days: jfloat,
    rating: jint,
) -> JFloatArray<'local> {
    env.with_env(|env| -> Result<_> {
        let fsrs = FSRS::new(&floats(env, &parameters)?)?;
        let memory = match floats(env, &memory)?[..] {
            [] => None,
            [stability, difficulty, stability_fast] => Some(MemoryState {
                stability,
                difficulty,
                stability_fast,
            }),
            _ => return Err(FSRSError::InvalidInput.into()),
        };
        let states = fsrs.next_states_with_elapsed_days(memory, DESIRED_RETENTION, elapsed_days)?;
        let state = match rating {
            1 => states.again,
            2 => states.hard,
            3 => states.good,
            4 => states.easy,
            _ => return Err(FSRSError::InvalidInput.into()),
        };
        scheduled(env, &fsrs, state.memory)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// Returns what [`scheduled`] returns, for the state after the last review.
#[jni_mangle("io.github.asm0dey.ankim.fsrs.FsrsNative")]
pub extern "system" fn replay<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    parameters: JFloatArray<'local>,
    ratings: JIntArray<'local>,
    days: JFloatArray<'local>,
) -> JFloatArray<'local> {
    env.with_env(|env| -> Result<_> {
        let fsrs = FSRS::new(&floats(env, &parameters)?)?;
        let reviews = reviews(env, &ratings, &days)?;
        if reviews.is_empty() {
            return Err(FSRSError::InvalidInput.into());
        }
        let memory = fsrs.memory_state(FSRSItem { reviews }, None)?;
        scheduled(env, &fsrs, memory)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

#[jni_mangle("io.github.asm0dey.ankim.fsrs.FsrsNative")]
pub extern "system" fn recall<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    parameters: JFloatArray<'local>,
    stability: jfloat,
    difficulty: jfloat,
    stability_fast: jfloat,
    elapsed_days: jfloat,
) -> jfloat {
    env.with_env(|env| -> Result<_> {
        let fsrs = FSRS::new(&floats(env, &parameters)?)?;
        let memory = MemoryState {
            stability,
            difficulty,
            stability_fast,
        };
        Ok(fsrs.current_retrievability(memory, elapsed_days))
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// All cards' reviews back to back; `lengths` says how many belong to each card. `at` is in epoch
/// milliseconds.
#[jni_mangle("io.github.asm0dey.ankim.fsrs.FsrsNative")]
pub extern "system" fn tune<'local>(
    mut env: EnvUnowned<'local>,
    _this: JObject<'local>,
    at: JLongArray<'local>,
    ratings: JIntArray<'local>,
    lengths: JIntArray<'local>,
) -> JFloatArray<'local> {
    env.with_env(|env| -> Result<_> {
        let mut times = vec![0; at.len(env)?];
        at.get_region(env, 0, &mut times)?;
        let mut reviews = times.into_iter().zip(ints(env, &ratings)?);
        let cards: Vec<Vec<(i64, i32)>> = ints(env, &lengths)?
            .into_iter()
            .map(|length| reviews.by_ref().take(length as usize).collect())
            .collect();
        let (train_set, card_ids) = training_set(cards)?;
        let parameters = compute_parameters(ComputeParametersInput {
            train_set,
            card_ids: Some(card_ids),
            enable_short_term: true,
            enable_sched_penalties: true,
            model_version: ComputeParametersVersion::Fsrs7,
            ..Default::default()
        })?;
        to_java(env, &parameters)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}

/// `[stability, difficulty, stability_fast, interval in days, s90]`
fn scheduled<'local>(
    env: &mut Env<'local>,
    fsrs: &FSRS,
    memory: MemoryState,
) -> Result<JFloatArray<'local>> {
    to_java(
        env,
        &[
            memory.stability,
            memory.difficulty,
            memory.stability_fast,
            fsrs.next_interval_for_state(memory, DESIRED_RETENTION),
            fsrs.s90(memory),
        ],
    )
}

/// Every prefix of at least two reviews of every card, with its card's id. FSRS-7 weighs items by
/// position, so they go by the time of their last review. It also batches cards by id, so ids come
/// from the histories themselves, not from the order the caller listed the cards in.
fn training_set(mut cards: Vec<Vec<(i64, i32)>>) -> Result<(Vec<FSRSItem>, Vec<i64>)> {
    for card in &mut cards {
        card.sort();
    }
    cards.sort();
    let mut items = Vec::new();
    for (card_id, card) in (0i64..).zip(cards) {
        let mut previous = card.first().map_or(0, |&(at, _)| at);
        let mut reviews = Vec::new();
        for (at, rating) in card {
            let days = (at - previous) as f64 / MILLIS_PER_DAY;
            reviews.push(review(rating, days as f32)?);
            previous = at;
            if reviews.len() >= 2 {
                let reviews = reviews.clone();
                items.push((at, card_id, FSRSItem { reviews }));
            }
        }
    }
    items.sort_by_key(|&(at, card_id, _)| (at, card_id));
    Ok(items.into_iter().map(|(_, id, item)| (item, id)).unzip())
}

fn reviews(env: &Env, ratings: &JIntArray, days: &JFloatArray) -> Result<Vec<FSRSReview>> {
    ints(env, ratings)?
        .into_iter()
        .zip(floats(env, days)?)
        .map(|(rating, delta_t)| review(rating, delta_t))
        .collect()
}

/// The crate silently clamps or skips ratings outside 1..=4, so they are refused here.
fn review(rating: i32, delta_t: f32) -> Result<FSRSReview> {
    match rating {
        1..=4 => Ok(FSRSReview {
            rating: rating as u32,
            delta_t,
        }),
        _ => Err(FSRSError::InvalidInput.into()),
    }
}

fn floats(env: &Env, array: &JFloatArray) -> Result<Vec<f32>> {
    let mut values = vec![0.0; array.len(env)?];
    array.get_region(env, 0, &mut values)?;
    Ok(values)
}

fn ints(env: &Env, array: &JIntArray) -> Result<Vec<i32>> {
    let mut values = vec![0; array.len(env)?];
    array.get_region(env, 0, &mut values)?;
    Ok(values)
}

fn to_java<'local>(env: &mut Env<'local>, values: &[f32]) -> Result<JFloatArray<'local>> {
    let array = env.new_float_array(values.len())?;
    array.set_region(env, 0, values)?;
    Ok(array)
}
