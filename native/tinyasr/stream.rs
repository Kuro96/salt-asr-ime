use std::ffi::{CStr, c_char};
use std::{ptr, slice, str};
use tinyasr::{Event, Files, Models, Session, Word};

// JNI owns each box. The worker closes the borrowing stream before freeing its model.
#[unsafe(no_mangle)]
unsafe extern "C" fn salt_load(path: *const c_char) -> *mut Models {
    let Ok(path) = unsafe { CStr::from_ptr(path) }.to_str() else { return ptr::null_mut() };
    let Ok(asr) = std::fs::read(path) else { return ptr::null_mut() };
    let Ok(mut models) = Models::load(Files { asr: &asr, vad: include_bytes!(env!("TINY_VAD")) })
        else { return ptr::null_mut() };
    models.set_threads(3);
    Box::into_raw(Box::new(models))
}

struct Stream<'m> {
    session: Session<'m>,
    text: String,
    committed: usize,
}

#[unsafe(no_mangle)]
unsafe extern "C" fn salt_begin<'m>(model: &'m Models, language: *const c_char,
                                     words: *const u8, len: usize) -> *mut Stream<'m> {
    let Ok(lang) = unsafe { CStr::from_ptr(language) }.to_str() else { return ptr::null_mut() };
    let Ok(mut session) = Session::new(model, lang, Default::default()) else { return ptr::null_mut() };
    if len > 0 {
        let Ok(csv) = str::from_utf8(unsafe { slice::from_raw_parts(words, len) })
            else { return ptr::null_mut() };
        session.set_context_phrases(&csv.split(',').collect::<Vec<_>>(), 0.0);
    }
    Box::into_raw(Box::new(Stream { session, text: String::new(), committed: 0 }))
}

impl Stream<'_> {
    fn append(&mut self, words: Vec<Word>) {
        for word in words {
            if !self.text.is_empty() && !word.join { self.text.push(' '); }
            self.text.push_str(&word.text);
        }
    }

    fn update(&mut self, events: Vec<Event>) {
        for event in events {
            match event {
                Event::Partial { open, tail } => {
                    self.text.truncate(self.committed);
                    self.append(open);
                    self.append(tail);
                }
                Event::Commit(words) => {
                    self.text.truncate(self.committed);
                    self.append(words);
                    self.committed = self.text.len();
                }
                Event::Replace(words) => {
                    self.text.clear();
                    self.append(words);
                    self.committed = self.text.len();
                }
                Event::Eou { .. } => (),
            }
        }
    }
}

// The returned bytes remain valid until the next call on this stream.
#[unsafe(no_mangle)]
unsafe extern "C" fn salt_push(stream: &mut Stream, audio: *const f32, len: usize,
                              finish: bool, size: &mut usize) -> *const u8 {
    for frame in unsafe { slice::from_raw_parts(audio, len) }.chunks(512) {
        let events = stream.session.push(frame);
        stream.update(events);
    }
    if finish {
        let events = stream.session.finish();
        stream.update(events);
        stream.text.truncate(stream.committed);
    }
    *size = stream.text.len();
    stream.text.as_ptr()
}

#[unsafe(no_mangle)]
unsafe extern "C" fn salt_end(stream: *mut Stream) {
    drop(unsafe { Box::from_raw(stream) });
}

#[unsafe(no_mangle)]
unsafe extern "C" fn salt_free(model: *mut Models) {
    drop(unsafe { Box::from_raw(model) });
}
