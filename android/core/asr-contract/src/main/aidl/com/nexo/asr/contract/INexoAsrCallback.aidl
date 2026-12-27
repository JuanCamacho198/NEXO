package com.nexo.asr.contract;

interface INexoAsrCallback {
    oneway void onProgress(float fraction, String stage);
    oneway void onComplete(String webVtt);
    oneway void onError(String code, String message);
}
