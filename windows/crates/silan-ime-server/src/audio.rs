#![cfg(windows)]

//! Zero-dependency native Windows `waveIn` 16kHz 16-bit mono PCM microphone recorder
//! for global Silan voice dictation (`Alt+V`).

use silan_ime_core::voice::SAMPLE_RATE_HZ;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Duration;
use windows::Win32::Media::Audio::{
    waveInAddBuffer, waveInClose, waveInOpen, waveInPrepareHeader, waveInReset, waveInStart,
    waveInStop, waveInUnprepareHeader, CALLBACK_NULL, HWAVEIN, WAVEFORMATEX, WAVEHDR,
    WAVE_FORMAT_PCM, WAVE_MAPPER, WHDR_DONE,
};

pub struct AudioRecorder {
    running: Arc<AtomicBool>,
    samples: Arc<Mutex<Vec<i16>>>,
    worker: Option<JoinHandle<()>>,
}

impl AudioRecorder {
    pub fn start() -> Result<Self, String> {
        let running = Arc::new(AtomicBool::new(true));
        let samples = Arc::new(Mutex::new(Vec::<i16>::with_capacity(SAMPLE_RATE_HZ as usize * 15)));
        let run_flag = running.clone();
        let buf_ref = samples.clone();

        let (tx, rx) = std::sync::mpsc::channel::<Result<(), String>>();
        let worker = thread::spawn(move || {
            let fmt = WAVEFORMATEX {
                wFormatTag: WAVE_FORMAT_PCM as u16,
                nChannels: 1,
                nSamplesPerSec: SAMPLE_RATE_HZ,
                nAvgBytesPerSec: SAMPLE_RATE_HZ * 2,
                nBlockAlign: 2,
                wBitsPerSample: 16,
                cbSize: 0,
            };
            let mut hwi = HWAVEIN::default();
            let rc = unsafe {
                waveInOpen(
                    Some(&mut hwi),
                    WAVE_MAPPER,
                    &fmt,
                    0,
                    0,
                    CALLBACK_NULL,
                )
            };
            if rc != 0 {
                let _ = tx.send(Err(format!("无法打开麦克风 (waveInOpen={rc})")));
                return;
            }

            const BUF_COUNT: usize = 4;
            const CHUNK_SAMPLES: usize = 1600; // 100ms chunks
            let mut pcm_bufs: Vec<Vec<i16>> = (0..BUF_COUNT)
                .map(|_| vec![0i16; CHUNK_SAMPLES])
                .collect();
            let mut headers: Vec<WAVEHDR> = pcm_bufs
                .iter_mut()
                .map(|b| WAVEHDR {
                    lpData: windows::core::PSTR(b.as_mut_ptr() as *mut u8),
                    dwBufferLength: (b.len() * 2) as u32,
                    ..Default::default()
                })
                .collect();

            let hdr_size = std::mem::size_of::<WAVEHDR>() as u32;
            unsafe {
                for h in &mut headers {
                    let _ = waveInPrepareHeader(hwi, h, hdr_size);
                    let _ = waveInAddBuffer(hwi, h, hdr_size);
                }
                let start_rc = waveInStart(hwi);
                if start_rc != 0 {
                    let _ = waveInClose(hwi);
                    let _ = tx.send(Err(format!("麦克风启动失败 (waveInStart={start_rc})")));
                    return;
                }
            }
            let _ = tx.send(Ok(()));

            let max_samples = SAMPLE_RATE_HZ as usize * 180; // 3-minute safety cap
            while run_flag.load(Ordering::Acquire) {
                let mut any_done = false;
                for h in &mut headers {
                    if (h.dwFlags & WHDR_DONE) != 0 {
                        any_done = true;
                        let count = (h.dwBytesRecorded as usize) / 2;
                        if count > 0 {
                            let slice = unsafe {
                                std::slice::from_raw_parts(h.lpData.0 as *const i16, count)
                            };
                            if let Ok(mut guard) = buf_ref.lock() {
                                if guard.len() + count <= max_samples {
                                    guard.extend_from_slice(slice);
                                } else {
                                    run_flag.store(false, Ordering::Release);
                                }
                            }
                        }
                        h.dwFlags &= !WHDR_DONE;
                        h.dwBytesRecorded = 0;
                        unsafe {
                            let _ = waveInAddBuffer(hwi, h, hdr_size);
                        }
                    }
                }
                if !any_done {
                    thread::sleep(Duration::from_millis(20));
                }
            }

            unsafe {
                let _ = waveInStop(hwi);
                let _ = waveInReset(hwi);
                for h in &mut headers {
                    let _ = waveInUnprepareHeader(hwi, h, hdr_size);
                }
                let _ = waveInClose(hwi);
            }
        });

        match rx.recv() {
            Ok(Ok(())) => Ok(Self {
                running,
                samples,
                worker: Some(worker),
            }),
            Ok(Err(e)) => {
                let _ = worker.join();
                Err(e)
            }
            Err(_) => Err("音频采集线程异常退出".into()),
        }
    }

    pub fn stop(mut self) -> Vec<i16> {
        self.running.store(false, Ordering::Release);
        if let Some(w) = self.worker.take() {
            let _ = w.join();
        }
        self.samples
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default()
    }
}
