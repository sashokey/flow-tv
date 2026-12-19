from pathlib import Path
import copy
import hashlib
import struct
import unittest
from typing import override
from collections.abc import Callable
from verify_timeline import Measurement, Provenance


class Evidence(unittest.TestCase):
    @override
    def setUp(self) -> None:
        for module in ("verify_timeline","verify_quality"):
            self.assertTrue(Path(__file__).with_name(module+".py").is_file(),module)
        self.pts = [i*41708333 for i in range(605)]
        self.digest = hashlib.sha256(struct.pack("<605q",*self.pts)).hexdigest()
        self.provenance: Provenance = {"apk":"a"*64,"sender":"b"*64,"source":"c"*64,"id":"run-1","generation":2}
        self.measurement = Measurement(case="example", observed=self.pts,**self.provenance,
            pairs=[[2,i//2,(i+1)//2] for i in range(1209)],
            display=[[1000000000+i*20854167,23 if i%2 else 0,128 if i%2 else 0] for i in range(1209)],
            counters=dict(decoder=0,vo=0,pending=0,unknown=0,invalid=0,missed=0),
            pixels=[[9,9,4] for _ in range(604)])

    def test_timeline(self) -> None:
        from verify_timeline import validate
        result = validate(self.measurement,self.pts,self.digest,self.provenance)
        self.assertEqual(result["midpoints"],604)
        self.assertAlmostEqual(result["hz"],47.952,places=3)
        mutations: tuple[Callable[[Measurement], object], ...] = (lambda r: r["counters"].pop("pending"),
                       lambda r: r["counters"].update(vo=1),
                       lambda r: r["display"].pop(),
                       lambda r: r["pairs"].__setitem__(22,[2,10,10]),
                       lambda r: r["pairs"].__setitem__(23,[1,11,12]),
                       lambda r: r["pairs"].__setitem__(25,[2,13,14]),
                       lambda r: r.__setitem__("apk","0"*64),
                       lambda r: r.__setitem__("sender","0"*64),
                       lambda r: r.__setitem__("source","0"*64),
                       lambda r: r.__setitem__("id","other"),
                       lambda r: r["display"][9].__setitem__(1,13),
                       lambda r: r["display"][1].__setitem__(2,127),
                       lambda r: r["observed"].__setitem__(3,1))
        for modify in mutations:
            bad=copy.deepcopy(self.measurement)
            modify(bad)
            with self.assertRaises(ValueError):
                validate(bad,self.pts,self.digest,self.provenance)

    def test_slow_output_with_perfect_counters_is_rejected(self) -> None:
        from verify_timeline import validate
        for i, frame in enumerate(self.measurement["display"]):
            frame[0] = 1000000000 + i * 45934800
        with self.assertRaisesRegex(ValueError, "cadence"):
            validate(self.measurement, self.pts, self.digest, self.provenance)

    def test_stall_followed_by_catchup_is_rejected(self) -> None:
        from verify_timeline import validate
        frames = self.measurement["display"]
        for i in range(5):
            frames[100 + i][0] += (5 - i) * 12500000
        with self.assertRaisesRegex(ValueError, "cadence"):
            validate(self.measurement, self.pts, self.digest, self.provenance)

    def test_invalid_measurement(self) -> None:
        from verify_timeline import measurement
        self.assertEqual(measurement(self.measurement), self.measurement)
        for key, value in (("generation", True), ("observed", [1, False]), ("pixels", [["1"]])):
            malformed: dict[str, object] = dict(self.measurement)
            malformed[key] = value
            with self.assertRaises(ValueError):
                measurement(malformed)

    def test_quality(self) -> None:
        from verify_quality import validate
        self.assertEqual(validate(self.measurement)["strong"],604)
        self.measurement["pixels"][:3]=[[8,90,90],[90,8,90],[90,90,3]]
        self.assertEqual(validate(self.measurement)["strong"],601)
        self.measurement["pixels"].pop()
        with self.assertRaises(ValueError):validate(self.measurement)


if __name__=="__main__":
    unittest.main()
