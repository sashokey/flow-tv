948s/^(.+ = [[:alpha:]]+ )(.+)$/\1!crate::gles::active() \&\& \2/
986i\
            if crate::gles::active() && class == 3 && engine::needs_vectors(phase) && !output.is_null() { crate::gles::cut(output as usize, use_next); }
1123s/^(.+ = )([[:alnum:]_]+)( .+)$/\1(\2 || crate::gles::active())\3/
1134s/^([[:space:]]+\|.\| )(.+),$/\1if crate::gles::active() \&\& !neighbors_ok { None } else { \2 },/
1253r dispatch
