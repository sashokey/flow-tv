194a\
    size_t flow_count = 0, flow_outer = 0;\
    const size_t flow_limit = 2097152;\
    int64_t *flow_times = NULL;\
    if (s->nb_streams > 1) {\
        for (unsigned track = 0; track < s->nb_streams; track++) {\
            size_t length = (size_t)ffstream(s->streams[track])->nb_index_entries;\
            if (length > flow_limit - flow_count) {\
                flow_count = 0;\
                break;\
            }\
            flow_count += length;\
        }\
    }\
    if (flow_count)\
        flow_times = av_malloc_array(flow_count, sizeof(*flow_times));\
    if (flow_times) {\
        size_t cursor = 0;\
        for (unsigned track = 0; track < s->nb_streams; track++) {\
            AVStream *stream = s->streams[track];\
            FFStream *track_index = ffstream(stream);\
            for (int k = 0; k < track_index->nb_index_entries; k++)\
                flow_times[cursor++] = av_rescale_q(track_index->index_entries[k].timestamp, stream->time_base, AV_TIME_BASE_Q);\
        }\
    }
197a\
        size_t flow_inner = 0;\
        const size_t left = flow_outer;\
        flow_outer += (size_t)sti1->nb_index_entries;
200a\
            const size_t right = flow_inner;\
            flow_inner += (size_t)sti2->nb_index_entries;
207s/^([^=]+= )(.*);$/\1flow_times ? flow_times[left + (size_t)i1] : \2;/
214s/^([^=]+= )(.*);$/\1flow_times ? flow_times[right + (size_t)i2] : \2;/
226a\
    av_free(flow_times);
