186s/^([ ]+)([a-z_]+) = [a-z_.]+\((.*)\)$/\1names = \3\
\1\2 = ""\
\1for column in zip(*names):\
\1    if len(set(column)) != 1:\
\1        break\
\1    \2 += column[0]/
