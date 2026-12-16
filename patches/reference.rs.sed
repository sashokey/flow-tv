995s/^([[:space:]]+\()(.+)$/\1!crate::gles::active() \&\& \2/
1024i\
            if crate::gles::active() && class == 3 && engine::needs_vectors(phase) && !output.is_null() { crate::gles::cut(output as usize, use_next); }
1144s/^(.+ = )([[:alnum:]_]+)( .+)$/\1(\2 || crate::gles::active())\3/
1177s/^([[:space:]]+\|.\| )(.+),$/\1if crate::gles::active() \&\& !neighbors_ok { None } else { \2 },/
1294r dispatch
