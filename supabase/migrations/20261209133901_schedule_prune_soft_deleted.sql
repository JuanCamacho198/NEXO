create extension if not exists pg_cron;

select cron.unschedule(jobid) from cron.job where jobname = 'prune-soft-deleted';

select cron.schedule('prune-soft-deleted', '30 3 * * *', $$select public.prune_soft_deleted()$$);
