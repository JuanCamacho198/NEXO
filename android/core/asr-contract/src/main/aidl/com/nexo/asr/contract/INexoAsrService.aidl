package com.nexo.asr.contract;

import android.os.ParcelFileDescriptor;
import com.nexo.asr.contract.INexoAsrCallback;

interface INexoAsrService {
    int getProtocolVersion();
    String[] getSupportedEngines();
    boolean isModelInstalled(String modelId);
    long getModelSizeBytes(String modelId);
    boolean deleteModel(String modelId);
    String installModel(String modelId, in ParcelFileDescriptor archivePfd, INexoAsrCallback callback);
    String transcribe(in ParcelFileDescriptor audioPfd, String modelId, String language, INexoAsrCallback callback);
    void cancel(String jobId);
}
