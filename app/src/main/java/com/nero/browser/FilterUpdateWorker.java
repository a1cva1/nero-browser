package com.nero.browser;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/**
 * Periodic background refresh of the ad-block filter lists. Scheduling
 * (period, network constraint, unique-work name) is set up by the caller;
 * this worker only decides whether an update is wanted and runs it.
 * A failed download asks WorkManager to retry with its backoff policy;
 * the previously downloaded rules stay active meanwhile.
 */
public final class FilterUpdateWorker extends Worker {

    public FilterUpdateWorker(@NonNull Context context,
                              @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        if (!Store.adBlockEnabled(Store.prefs(getApplicationContext()))) {
            return Result.success();
        }
        boolean ok = AdBlock.updateFilterListsSync(getApplicationContext());
        return ok ? Result.success() : Result.retry();
    }
}
