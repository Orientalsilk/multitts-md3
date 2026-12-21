package org.nobody.multitts.cloud;

/**
 * fix44：内置音色标签词典（840 条，gzip+base64 内嵌，来自「中文离线全量 v11」总表）。
 *
 * 打标的「关键词」一路只认 CustomVoiceDictStore；而它只读 files/custom_voice_dict.yaml，
 * 那份文件要靠用户手动「YAML词典 → 导入」才会存在。装完包直接点自动打标时它根本不存在，
 * lookupCached 永远返回 null → 关键词命中 0 条，用户看到的就是「我发的词典一点都没用」。
 * 现在内置一份兜底：没有用户词典时自动解出来落盘，用户自己的词典仍然优先。
 */
final class BuiltinVoiceDict {

    private BuiltinVoiceDict() {}

    private static final String P0 = ""
            + "H4sIAOdHKWsC/+V92VMbTZbve/8VjpiXmYhmGkms/TbTHXPvxL1f34nojomeuHHDUUCBCgvJLGUQT2As9h3MYsAYs9tmByP2/2VaWSU99b9wM6uyqrK0nJ"
            + "SEpEq6o8vf1x/5s31O5smTJ0+e5R9e6YtnfxkYT8SPtKURfe9Ov31CsYPUyMxrbekUTcaSW7va1cTrdz7fazR9p02PJU8utZVpNLr8z32h7r6/DEyYcG3g"
            + "Lrl1kBz5hsYP9MVNbXT2r/ejDTXVr7SNrb/ej/3qH16lBt6nYlOvflFDPcqf/vTHV2pf1Tt/7avfqd09kY7/jCjN8u+V5p4/9kS6ZPxb0fZpavNCO/vy6r"
            + "+H51/h/5scO0exIe3jqTZ1rH3ZQic3xsh//csv/zt5MoViceM/9fOV5OUlOrlHsV3zr9W+jOhHj6nVWXT86ZWv+lUi/g3/CI0M49/11/tPiYdp7Xzs16+0"
            + "eCxxe4z/fb6KFuZ+/UrfHtQG9snPD7XNxV+/Sj7coafvZHxMP7j49St0MJiI7+J/D1+j4Qf888s77eIe/33m/OA/GV2fo7HF1OrOfw+sm3P5G33ih/59Qj"
            + "vYQp8n/ntgQz8aS218RrOT2u2sPv5TGxg0aJpMDeI1mEqenCT399DMnAnAP0weH/7qHZmo7t/+quqV0vLbV00tck9P9+v/+t2/Vft+9eqVHG5TwrL1Y/yD"
            + "5kgL/k9rOCx14P9CO+va0Hjq6D3avcALQgba5HCL3PXbV61yhxSS8Q+kNgzskeUw/v89Ulv3b1/9X5NBayL+n/GHh1uVFjncjLHV/9xYjX8UVMI9v32lbx"
            + "0nj3e0lRP9+y5ex+TTCv7/qe8reBXx34l/gnnULg60DzOphyf8w0xm/DAz/lzM+HMyE42o4bZ0bvLgAg3OoNM5/KebXGC5RjeXFhdrhKPNzeT1AbrdQzv7"
            + "Nl9oZhedPqa2VzJZC8CsBXKxFsjJWofS0mL8F+Ut1wrV1dq8/Vv1q9TGl+TTnMlJIj6BN4hNfSI+TfTBwP5vCOuY3clbNDqcyUoNzEpNLlZqxF+lWpi12l"
            + "ys1Ra4m0y1U87dBGuGrIpBWx7UVx/wH87qBmCZ8hA4ukwz25jAv2A9tz9P9PnNZerxA5a21McnvBb48NA//MRrlMGBH+TAD3Dgz3vX5CFrxeyaIsQP1hFZ"
            + "VYTN7/O1xDP5TePlF1D6fsktffridS7pk0P4R8zC0RPbOpnNEz2TsQCzpT7uoviedrqIufqN+fudTWTIIv6TsL2Amcvgxw/y4wf48RfGTx58UA7Q6jf8L2"
            + "x1aCuPmA9bYaBZbD6c6IsHGUwEQCYCABOBHExkbCe6GrnELJBFzEy1jf+SrMKWHBjMeRbBYva7rHKG/54086cEQsaqvKKF7HewlP0uq5iZ7PjFZCcAsxPI"
            + "xU4gvwPIzU752KiB2ajJxUZN3psG5qM4FYaPoJJssVqY+9pc3NeWSGVks1+L5ef3oFn0e9Ysqq/u1uaPtPFdfAqKdlf6E8jGn1g2GopnI5eRmmHf5c9G4W"
            + "YRyCnLaGN1t5vFIizXQHUpLFfwVPrFTTJg7+TSEnkQn6+BUAoVAR5a7JFlcuv3UrUXLn5//D24mtYwVYBTQ/revrndMKt5X3ctXnNcRYrmtQyX5D+D+/HP"
            + "/5Y5G+vLyZM7IZRPGifgwv75lxycuNf1ZZ7qNVW++rq6upr6mobGurpqf3V97onIijWnpUWW33bL8psSnY4lW9k+JRxSAZvNHjfZSNzOocHdl62Eo2q4Py"
            + "gDitgBOEwvnL9ASS5cZWHW+xQJnBpz3JmZnRnRLL7eLmBxzUGH/PhkYYdsPuZQsfcnY3Y5k59G/D9q0wf/VBoOSnEDNEjEEhLhcEEhLCd/fcASOUPE+ugw"
            + "X4kqrzFQrPxhDqOSMfO5p4AC7AnQxn4UqmByMF0xrVq4dunt8kEb0+eakI3TAq1f/nw8R6xbZc6KUoDDwOfvJToyihbjEh2VvJPSxfXFw8vnmrPW6SutL5"
            + "2URlQrdVHr7aqB9qHL3NM/LXjmky/KfqmKKlUtaqQqqlZhJQvKbgbU5jo1EH+Fdj4lT46SBwMv6xbe2xWAFjfgYnNkWrwHJGIbRBXoSkLHTTa01YXE/bho"
            + "NighsjuogmaAC2Mzg2YmX7b5Q9jqiMBsd0RcLH89KCzcoYCLMeDRySSbaIJ8dEdWrMPO8UhW5fFCHteN/RVRORvQANgsa++/vHyhhe8tDMJhe3VBfMdlFj"
            + "E3/pG3oGei2Qkooag/M/qqOFE3tHAnf90NDMs4vrBq4/PaUEysqDPDYxfgePQCmbxg4rSNx7zFmcZ85iPOhQtoc1DmCCVFMDyU7AgpJHIuy8kn8478Dtl9"
            + "4Gtf90qlRIp2LhbBaJCnN4JpquLnlRgr1M8Vrv404dIXP4hBepfKsYtNgEP4xtNLPJ86FY71YQIcNvcn8j97ysVnBU8slbf1KMKeoOTsWakEOFBYXHGJzj"
            + "M/5zzzp3FLnMnD16mN1XzZducoPO88Kx3bPg7bvky2tR9f8bq94NU2z3Yf//h3M/94KoaKriKk5W9bZ6JZlvKwrYVIB7CWJMBfNZflmVodFdFxw122tJVK"
            + "fV0X6w5A/PL+athvb4yzfnufr4yRsabMGSFh2ofNvwwMmscqZsb80/SDiYzYMEIl5/Eh/e3BdOq/+KCT3q5ayIdb+7wXl/x9Z4Wtl3Ek1XKOLIf25Ngjnp"
            + "98net5x70+IxixIwIcO+agSXrqaBHdPOCPv+3LetM3VWotX+vWlumsLP6a36ZiK1VukbqDwJXGDaIBZmsP6IgcSig+6q8RLqCqRQ0pXRHIB8AgKEe3e4n4"
            + "Q3Jh7GW9IraopmssDLHqQGxe0emM9mPbewlsUfuDeBkwhfBquVAOF09f9N3dF/jWXcxC98ugSeQA7OkhZ3HOl9OXcxC3qE2SElJgAXEgNvv66qM+eOV9om"
            + "sxix3CRwbkZ2IQNr9kBi8XCzvL83BiVkS8m40nWFCPsRB6jMYPtU9LJkHuU+hlxry0qFKPBC46HTfZN0s/8NhPW3i7XgR/m1dk4aUQeE5bw9TkW3lKPa7+"
            + "XQQBkzD2Wl9jdW2dr6621lcT8MEh7xlYqhZmLxNP4yh28LLiZ0yOGurq/L4GzI/f7+dxn4alCmLtXrv4KlqpAyNDobah3u+vb/TV1zdU13GyGdKxlLnrM2"
            + "0ollqPawN34mXTtkrhTkUOS5AT0YWh8no/oK0vpzbmyWVx86JAqTXeQ4XJcTDZ68RWSViBLLcMXNapKCLI3H4fFs6ks1fen4d0MPt5dFYf3iTXzpnF3NIB"
            + "HwSlDo6syGlgzgW5g6u8CbNAWWcMEqK/2WnDIhTIQ8wYp7hxApCdV5SY5Tg/hJ8nooHyEDAHlnW2itJTpZyx4mTkHVdC3rnuHZuL2jVxcGThmPP27SrUVu"
            + "a6Nq0yIb0HHysdMnCxSIfR+8Xiuv44bfpx3NvgWVFJxT/tmQvB50bKgxt40SoWaNWCrzdVTbJS1SJVgUxlAunjQ3wdTS4TBb938yJdHYQvvGJtVUEpUtUF"
            + "eriyQO1J0JZutKtD/cNP8UzhqBSuCsEOThZisbSLF0e8xICQXNWmYmpbsCQC4poOo0zdzCb332vb2/gTb53a8cFmxAK0VUVlvMkAUcwGtR4Df6DNaX30On"
            + "H342XduQ2eOokQVr3BKxeVOeynQW32k7HFxOMQnoHSvCo2lqTECTZaMMFyVfhdVXcQjA7NgrRYO0ejI1SJe34WWmR2KPjjc2PBXKzsHeOv4NhEDkuVCn+1"
            + "1wkLYL5LykDZiTCN6tLsVsFLC0TUqi78q40cpf1QmnsGkE7Y/QpefRT7gY5m89Xg+R9Kxe9vi94mopP6oUtMFqSLtfhxIn734t/MmlUzY4Sv77Ig6Xw8Da"
            + "UWBwrUd3kohTKFMBZx4KnY6CJSQPQCmGyVBWnN0bi2vkyWZ2YiT/3B8cmV6rgjhCqGhIOngxtGHY8Dh+jhLHEz8Te56lB6GZNYht6f658+mNXdC45rL211"
            + "j5LE9EaJNd6pVPUbRiv4zJgNSiclNoQp1o620c63l51qGCKsvcHnG76nyNA1xg2j0zB8nYpdo4Vd/L3M53aDrw6y+w3d3w7fTnOgncnY+Kr/mEOTX/4uXm"
            + "aJE8a4AJkJyID0ZEHSOZtcJvfE05mCb0miCFCbWkUqcGCTQanqgm7KmUA6BTM7qe3p5AmeiNuXFXL3Rq6SlKqwyjOsMnAW4yf66BlWUfripmhx9ybJdr4x"
            + "jzcWyDKHlQH+XvYBETRXz/yVeyLSYXQa5ieTi/do9yf+np2UECjlg0CIZJETa5/HWCaQsrb4Bc0cFMiatcZmM5oXl+/XHSS2f69KTOWqKHBPyATSSfs4jM"
            + "a3tOPr5MnR34OboUWq6lcN1cD1zWSDWtW59xMPsyg26laUHhfXw9dkuauqDZPcC9pMGTjKFJbTD09o7UGfnvhbLLeLZb8DWz3d5IUmDOyUDBydnr1D9O2T"
            + "SY5wFS1NkqMqtulkLmc2zMXY4xbany1VOmzxzmNCYI9KLHm5yvDV5Uq3ScdZzNygjQPtchCLsmirRM6tEGS6OADKzP4u/gq/61emjogqG1oRSC5yEJSfoz"
            + "199/NLLGZRFTRsSl7pDhZGWT6d0a6utZVNL8/WHPx0KNz0YwbG8qPfXZXM8fR8c6FoETZVPDne+41lA62ndKQ1H+QP174uJB/XXm4EZFF2J52QFuORuS2f"
            + "uXOg7ORh/QaVuPFIWXer5KCUTSdJENLaWZCUvfNBbX00tbGKdh9e/KsNKUSoENdrm2S4TMCrRiaUzkg8Rpy08RM0syhe/Ah5fms3vYgybEhlQVIGb+61j6"
            + "vYkIJsqRxOhgICuSrobCChMuQNBnPcAjuksyCtSXlC15/R43Vun7SHoTUm2X1kDxP1HoQe27JibSaTu0/Jp/Xk6KZI0SVv8FY03ge5Qp0FyUb7c4RauJCM"
            + "irlg7Hkj9m5/ELx6Z8W6ZvloD/NaGsc7I0DFsmS8tuXBjoVzsXI8ps9+q2RhmlzrQjR1p5LfujBYFzPY7l29/PupIhauaiM5y1gPVPVwihRnQunEPQ3pg1"
            + "ep+JZ2tuN1lVs3e0bGvvHs00JuqPjAgsyZHGiLyS/o+DO5oh+PauM7BZp5Vgd08fJ93xATLiTT2q5gHmw2qDU53xM3s3jrJOLrL94ANthsIkEp5BdYYi8b"
            + "1J4RbeNJu19Ecytetq8oXCX0k03QLBlB/qD1nwmkmSkDd8ntQTPdS8BAeLytDateDXODD104ytz7L/hDs2u5Yw9fTq5/mxFNYeg84+UDEvWsWDonHzYxQW"
            + "gfW47LXj6jp0UfGm/DRrwc55kxC5IyFhvVd3dL9IRaUp8sWYOgsSJGbCz4OpwFStkbPsCfPjyeuFssla/2GTUTJfOmTQxmMAspE0jZmZ9HByOkJFTBWUjl"
            + "f7eRjR4j/EjYTCBlbmkkOXbLidgQvaYnYc5wnnXg5euAXG1ZkPY8pDZWtZM1/IkV1dCP7cagSm4XkSqwV1Im0CrIdqvF9rG2Tg7EXvzRElbN84LvjciCpP"
            + "PxaQnfLDjeiHyXuqTXCpvkPjVf5hykizmsrApwtZQ889MhzwgOhM7/bFAXK6czaG+qkqwUbtraPLTKCvmVB7cOkmU2OXOOP6/bXLiZI/kk5K08rMJ5BBk4"
            + "ytjmIklNxn/7zIRop6cR7Et0pSl8bWBWYCaUMni2qV2tEjF1OadfkHvHPSk92FhtUyP8KckE0gm5OCUlNNMnxBM/ZBDT95ZE4ZCHaMCWTYNRRgxyyETm3z"
            + "C0UqIbNPtDcRcpA0dZuzpExyNirBExSEmmcVOk6o0MPQq6YXahKLSzrs0foeOv4jkFSHJms6rkm8eZDrVrkCQ/DBefx5lXDRIhW0XjqWii+gX0GGVBWlM3"
            + "jqY+ETEX0WVELiOGQSCB7uN0GFsfMrXylFydfvFWPWGR2A895OqiwFPhwrlq1mwNuZ1nHmWvG0ELb0m4Cr5tg+m6WZAWQyf6GEnHd6frPqfwyTPqTxcRKU"
            + "ue81SupzcdRpm/eSQyAvl5MyU7791amT7UmLFe44Hf8PyF4SlIQ9qzQCbiOIYpzE/rl7d0valbJaJjwWM6A0fZeRjRLucTj19yn9MvR12ZPVWrjFeabvLB"
            + "oUzpUFqzafSBPOYMbOBPLDdEVAWbYjiLqk/nEVssTFBuaW5HCuuuAP3J2aB2uS7Ts4Fvxvmq90KrdBV7sTCoJvd42oIWUl5Zse6KZDPabanj2AKVLOFls0"
            + "gCNMGNkQXJToX2fg9/3lsnTWakhSmRsABng1KWlmPkSWTvRsAnEYdqros4G9TFYGERayWoFJGLFW7OUTaoixUh044MqrvUfPlzIx327s+KYq/sxbCb8KH/"
            + "Rs5DDtNxlLXVR31/rrhYYK9jgIvokmAmvuBbbgcYaZeBYxsGkCL6C0cFGpi8tgEe3ovxkfJGJRd/8FHTjaLzcXug3y0S/8DZt5dVq685SEJjiLePPG5BhR"
            + "izIC3mT/T1TfIKdr/pJfOZL7nNwbxCqbNBaVOzwUm0fpuhFJ6RORwoXVWmTjAhjIVQZsbH8ffSOggbBdZMm7cHDGzMBFK2lz+m1uPE/v++K9zDggp64Kxh"
            + "ysjqdO54tQKzFUojhiHjwV/ivvhk4GgTlvd36Pgn58nnBVXGstk0grXymQ8byE4IObmKmJCS3/ErE7xuzAU5T6O8CbNBzmSdxfCZi/YP/k78IW84FQPeuE"
            + "sFpGLX2sbpiw/ljpKT2czlsq79YP3rLGCr6dMFio0Rf1D+F+lCXQPFngQM3SSfpQpu9JIDzbJptnt5WQWxJDjEV3LF9ZKdX0TlIAET26NGIX5S/on8KwRK"
            + "dwaSTsZaDAs1qZj1iP++hxcbXIotuBbLrQIWxEvH0WlYj6cGF/Afn7sc3stL7qG8Wpka3ElhgOysmBkdfzOz0kaqrxhl8zmHYiaQzsr3FVIXBy6kkz4vBV"
            + "TSef5mMPe4EeOnqHBtHRZmNbWOofE1TiigJy9elN5uFY7eTIexbCUnZqDQzQL9+xXXcpS1kIoPNO4EWCiW/9T6OTpYf7H8dzc1VwPd/Kxhu4YNGl57+c/Y"
            + "mKkamOca56o/PYY/0TzshMZamAWnM33qxz2aG/A+I6k14H+L7eQm6OB0YegKHAxoQzFOzXpPUlTMRp6NdbW+Ol+tL1BdV8Nr+pmGpdsq/eDLp35cHruqeG"
            + "+S2X7VX13vD9T4fbX+6kZeq9Y0rJW5uq992PS+QF60R26R8O9//a//6auuf232VbbZsUZtjlgUXaEP88SsLyw0q5z1d56nBtn58AfymQ8bZTUmX9RWl0qe"
            + "h12OhoAMr9VurZ+Fz2pG8bOtWkV4S2EZqavJY9EclF1WQhvYeqkVnFmZ9dXmI7M2iiqjoRhRRoUdIy+2HAkzXfVuAy/LVNUzNh7bXLbEqq6SFl+Rc+XzNe"
            + "YlWo1u0TraSzx+ATMVRLaOi50rrjr1MeqU7a9asr6qJUr4Y5iqqc5HtziozD6kL716nevA9OVzztgoOhm7g5ijl/O47VKV1VxVWZ3+aApHA1a4nIXLtKvO"
            + "y7SrdlsJM1No6rqUZo8HFm6H0twV6Y609rzuD1b97g9Vf1akCPn1B6lH7ZJC//P3zKTYWCYIJdfvsQoLLOBPmACGdGb/Sw1HlUI4zfgNVh/FudRAvPRV+g"
            + "0uTQH7Dd2PxqUUW2c2g9rYhLZ+ix4+Et6N60BuZvuUP8iE9Pw4ZdA2myg++UJCxbIJNomzyXsGMn6DmCLd3Uzz1PHHcmX8nE1ON8fpSj5c4E80Jshspxe3"
            + "TOODhVAtPPqpgAxl4RytlHWSGeF6Okzj2x6nTE9vpkYKTuosW6xNWQxoRigk5fUfIu/kECwXDMpux4S/Uj0rF1HrhLLQIgVVJQTKNQux+7/og6f6xP3LfU"
            + "Sg7JMg7DZAtu1xi/FDbaUMsl2Ay+zZLBNxdFd5ziKvrtLOxyPo68GLX2rC1lvX+2gWvt8yL6OkcOdDEWGDZeO8PE4mZnreqGF4ekyA84y4sSNA+yeGgbSE"
            + "vywcuMuRYha+rRWqhPO5IZX31ZfhuDvIkejuoEuiUXzUi1imLEul8GypaFojmeT0jQc1wRiS+1QZpriPyZvEBKfWvlW48lflVEUvT5P2spr09rrwvKYX5l"
            + "Nl5iYtjyTL5LjSSPCVDQ3kcc6Uw9PEUN0q8zZkq6uuD6b6ogyx0OU1hYpb0CaFs55Nims5taXJvxthD/HmJuSeG3324kWHGDOsd0V4O6Yr4t4xyQVxYpDY"
            + "g42jy/uYYkWnly/SpVGccEe55iRbNGLkI1TBKcf65mtMliV5mbIa6o/mZtMcpCw+LCeHlgrUbXnEzFT6/tvKdeS1sv6O5PgF/kTbuVHlLWhD2+OUiYkZqM"
            + "+csCGurGHFvd51stc7EtQ8NeRp+anuiNoWUV+TtiBNstLKEG+OOE42B0Hd4PF1NLlcZKCLSAcmnQLSIyfkWr60GXAA9F12YQjFTl/MAzRls12R3BZRGpf2"
            + "OL0ZrYxpn5cLVKh5rG5FFCplua/Dn5tfc5CeHsOr2vpBydP+K8mr1KG+7YrkZtcet1PqMMf/YfzkhYebWtv4nWHXghuZgTAZB2Ol7Q/7LJchZaZHivRIwG"
            + "ra41a13hX8vdDQS8oyyW4lbWo61X5VAUU5C5IK9cZ8cus7mllKDY/lFu3y72c3Y1E1HHLfx9L4cQBOYMTjqgAxwRYDcqusRGVwTVwY6yHxZ2rjM9pZdy/F"
            + "izgsyZJAmsQet8zweDEWgaFISnWCFMqh1KeE4SV1EHbmcWrvAFrNnKdGDk69qOBB+e8OKuQw6IBW2YWxhPqcFF9cuy9ke5a4K7Jl3Sjuuonp9o3CFktEOx"
            + "+19dFCJZSXLCNqEQ2XSUBK3PXxjAILxJgFp39+2QeqsX852zttb7/ojW1l3EaM+xpYQMqFsbJtF/Xpc31m7rkPY/UN6fdyK/oQX83NacBsmBOhH0xk5MZ1"
            + "RLpUJarA5DsQh/q5z8mJs9JXASmOBzK/cMtuF8bhYvDK3ac7Lz2Vv4+kMD7eYuWvSOEW/AtekUyg1bNlK7XxVV+8Qg9n+TKVi5nnC5b5wActiY2wF8RoEj"
            + "v07PDz5xPfHVTd+iyDeBthE5+42YO0WmERm89lgfTHa8MqByoD58JYl5pVFPtRhP8+h5f3+SvRgYl/G4FWwkY4YnS0iQ6HyxTsXTAH/WokCu4DC+BI0sNs"
            + "4n5cmCV4I0O9AuxxZ/rhoM5Kkx+Vwn3g/FsAh4G9KXcUvVdqKERCwkHhtxE28cnHbW1nXhA1ZCp5WHxsBHsM6DPvhWGhHd+/OSaSA3GYmF1DI5NinMM88h"
            + "mMaxGmz4WSo16Za0/0yukGBVo8KYdDqDgupChUmIcO29STQthrMVHOsagahXWRBXDoXzvQ5356vwU6OUq0M02Fout9oeS+Qwrz5J51G5lyn1w7FoYJolui"
            + "3OtZ1HU5w8pTL1mtouez0IIPWogBOs7YEOfo+kysFVD4boqMi/7dd/dF32NbToVXgY47q3BwhvZ/lMG1VvS1UglKvHslhdhMkGCzk3lh1qBXCndyJMmBOC"
            + "txOIZJKks57mJ3xFvufnibxkQi/pCcnRKKiXAbvCNsBOv1gvZEhR1E8MnMYFw2XcEHdDlVUpgjRzaCNYzQyIb3S4D3KXwsWwB2G0On8nNKDhUrReEo51YQ"
            + "dntXtB/bUOmoym/isBLkPCDYCEeC1heSqzfPC+orhX8izHGT2gj61hU7hXykFb/TUNPZl4d57aocmlwsW32BoniIci/GUXdG5+OGOItA7o1h3sXSZRElT4"
            + "7Q921hzDpiNPdw7sY2xNFDB2fa1pAw51h3UMIfbJpShLMO09P4E+aS0yuHYf+KBXDWIH7o9rBwzoKyPcOaHji+jy79kl/wDbm89lxY5bsqwmqGr0L7tCTW"
            + "mWB2/OVxYqNsvaqPPghkG4VUjkxZAGdDz26IJFLdagfs8rUADgMTM+jbJ2EY6A8qHA5shKOTVm8LaClcdhaiap8iwadzn+JSqvrjQ2r9s0D7oJ9Yz7w3EB"
            + "bkmNnzm/i6LJCKbee+5LSnsaCNzujnj8KYGUZZlTxOiWDmKaFPnwjFBhEWXz7Par50RgQSKXIat/Cunw7GEatPS2hYAC9SNA/HdjSbY3ttFH95vq2Vzewj"
            + "vcR6FHg3MBiH+sV1/JUrFbMINyTPDaCkBUul7qbdjgBPn2WNjapyPZEmxGW4Xq6J5JcP8f3yoUy/PKSOrKUo+XOaquAPfFCzEI7KGbjHnzCas0Mx4jDh2D"
            + "QHQ+8Ie6v4E4aHLtUd1p8l9pcN7DfeNd/r07sCvagpcJCpBWB8R8v67LcCrdNykN4kKbz96kAczb/6KJZFml4eIrv3MS0Ncm9KnJicXlnhBBbZCJqAtTSC"
            + "P+9D95uDchhPLixCLMjRpOdjqb1VUQKLeuVwO2f+w+4nTG1ppIBn/YpsArJP/flcBvzuu/4CFGRX8aXo5mnTNGWKZuLa9oT3W6E/qPRxLpUOhPW0JGcFSJ"
            + "V4K3Om3QIwEeKHaHdEGNNT6oKTb+i4Uw2ggJYKZZMZbmx1Wmj1yhM6EGfKsTiDTR5tACvtBTR3LOeNvYXz3EcBTNjNQCJ+I5BDsUPmqhsH4izA1xikbrwI"
            + "CQyqEi94yISwYZloalqkzL+mPMIam9JvvZiL4VOBYkA6jfREXpiyjWEeMGN6bF8gRrDa4XvaM2415M1DoGQD4izsVCJ8r6IFsiptnemz9yI9ACqc9z+Fef"
            + "5LxB8KaPFevslvDqph8gu+1dgYmvu6sos/YdwS2HLgeERthKOTjn9qP8QJasG7tIn7dNmU8XSZXFgQ52oflcJdHFvDQjjL8H1b//BToBdkEmMgd8ELYWOs"
            + "StMf0IcnUdaBBtCB0UUuDBtmV7r4otJE2vXl8XaZec9cgAy/iqa1t6u89IN2Vq1ez6HZNSHu9yGFe78PKZn3e4Gsil4pDO9jC8A+zrj3sYfOoTeyZBQoIv"
            + "EFsIWXBWl3+9FHz8gD+HkRTuzy3aVJeD7XkcqCmHvEhkCOVLwFeJHkDsS1S1ZvPN/jSlhpliB7wwZQY/vpOvHwJTUijkumgxNt15EebDc5liwkl6J8waeq"
            + "zIlSsxFMCss37WvM+9tCSOGHdoXSFREpvpT/wVCR8IMW2IPqQNjwg9TAskgOySjvuhBNvy1AeQie+C6iXCMjmmFj6CMfvbeQeuVwrxzmvKKZCGsPbOJPJP"
            + "FplbhnV6uUeXYBJekrpIXaFbVXVoIqVGrJRlBny80GOn3UJ2ZFClXu5O3fzoxA5dlvz53851/LMGFdfLOnK4vZA/QhqdgBhklr4SqdlgylAz2IVNzPQj26"
            + "vjy8vr70NRgcFmYLSCF4ISRXYf6VJ3T+yXvFH1QV+FZpAeiNPrYvkGsIn0pqD2fv2gjHcB79rG3NCpQhAS8AHbeO3TFo/j3w8vbxtH5futaHiqN5cGxFVa"
            + "7Npmb4hcbjQni1opzkYwfiov5gQKhMCDgSwUY48X8H6yIJULsic9bARLBLoF0OCsNCp+ma4r0dp6VppTbmRUvT4jxXWgC3g1ekDFhONLW7TDq5w8cntfd7"
            + "gjBAZAQrm443QByjC0MtingM7U398r/8ooQxkucX0qQTZMQNss7mD2hkRyBOTO0P8sFCrP4Q1+j7tkBctKkS/sKQbc1C6FosrJNv8br0beafw8Q7Lg/v0l"
            + "hAuxeiLETQmGLA3nAAliid4RX4R2364J/EiPjqJAqUo6BsBFVPm/NQM4pKedk5Z4P7ZKgvoH1GuU6D7qBMSjJCu5aFWO/FZ1p8XCCBMZzORnAB9MCRhnLK"
            + "OTxOp/PirZHUrTa9DkmRN6/7pR5wZdJxVlzIXmrlKfn+RIwXS0Kl1CN398CMWBCWBy1n0+0K3d4IYUG4vgYLsWkXKn/LEhO+ILEsoLUHdDvs/fS3q2EwYt"
            + "aFsalPPI0nz76VyKooxQ5oVpU2GebCgthMkM6El4sC7IAQR3ZMgDP58Qe3092Lgw2T1eGvgek2AQzdYwX37CynzAR7WjjzbgCcLbu+mTwbFoP+FtVspg5t"
            + "XRfG5kJbXcCfIJ6v1kAgN/3moDP9pzNQaG8FN6yZjAvLjo1h6YfKpFX+0HorhduaJOU1/m9fYx3MTgbWkaf3X9yhvixTcqjFcNsX2JO2FLu7TyEv9WGegc"
            + "fCHJ7WxxLxW3E0VYsaVcHABDfIsfHWDlJrJ55fggzi+uWoxOXAAjkrcfHg9tMLIl2t/gaYFxPAWtupxT1RXqwUIvBmgagIGCzogrmYWX4o4oJazjtQh49n"
            + "jfhqMpkoecfhounv6Q13wwxQBHugoJlTAXZ3mxR+3eoLgNQ7GNeBvs6rHlVaYkkpEMB1Zw1Tx93YI/QwUqH5DSnht0q4SwXIZiHUhfR5GS0Mor33XlNvJN"
            + "WQ1t9tsMPUxlD61260hSmPrzhKCCTbHqcCvbaWGioop7f0erCmylfX6Kupq6trrG8I+Bqrq3OTnxVLWTkeS61eoeMbQYzVfri2TL+rsIx++R0qLFPZ+007"
            + "yXUgJ2gbdNCmoegi7K8TBfnZ82ID5LWyGdwJDIJu34Xp5MSUIO6hYATyDNFRKjuTl2hBlARY8g7W1hNRO+GkmnSY1SNgDO1covvbknndn2vj9JEs7xYwe9"
            + "EC0MUYHkc7+8K8GhjkQTFqDsCmP3E7KcYlEp9U+GJFgg4ASXKD6E4emdcuJ/AnyFFg3EYkpQPMY3SD7Ico7epav7sSJlWiP6j2B+G60CzE0lDf8Jd4/CLI"
            + "eoSkJsX0MoYhwWJB1Lhe39J/GNU/l04LLJz53GB32kbC6HQphaHmzlmQdFsYbSeMTttxcRo9h/H9BYwDdgB0U+z+TD2uClIBt0+Ve0H95ABo6NfaN31aFM"
            + "XU29fSDVzRrGGT8n/5d7R7gf9EQSoA+f3NwOuxNUxzbm7xH/+krewmH8fEcP6QwHYjpxjqwuUGUVYeNrXpSW3Tcwsb/2ltNLYU9shlAulOGJlCt8NEHd2v"
            + "iiFTTT1tzYA/zhq2iuaso8nl5MBgamHQ2zs/KdDeJOOLPRzqkg5LYwPt3Yh0h+hTmsjdUubcIRgYPR1unpK7T8mtA+hOVGmrqVtpJv4i+F2HxdjeGXS9Uc"
            + "wOKTcj7/h8vEtjI/m4XYCIlfngaw1UdzdDj7jmsGsZ0g8/L+nvkZReszcAuOXTYVYxjlPt5lFfXIfWo0K6q0ltleHUawZBzdij3dTGZ31o03snNyYrGIHu"
            + "EA6C0r4xjR720PGMKFFI+EwwPJGAFejCWL7WCY7HspKvtCQUVYJb+mbgqAnyfiFx+6mQxr5ls8TVDiUMXqsZBF2E2Uvt4wyUyFOhRegnryDg2cYgKO33X7"
            + "TdLyJIT5A0rCYN3WSe/KQhqQRtHiZuFvXFTW8j8kKKSppxQZrIAtAFGF1Jnhzpw6vemq4dfcAVro9JNDrUvu5BgVSV2qd9agfoxKPDdJIfZ7W1e8+PKdVo"
            + "JASVaGEhdMYv19DOIVSkpbJeIklpkkiDsx5QzaehLL+FvvqgffyRuD0q8NQtlxX9L//+ul1tN1pT5ebFDbJYeZX6/AUd7uu7016LFaYPK5UWGSwk7QbZfq"
            + "TRFfR4LUwxaSwzTUr4DXDVZBDUo736gIZP0cyJIFdmTGBUbQXNaAfhsHA8guLDBW2K0pNO2pR0K5AbjEHQQ3d1VBvYwNR7fhwYIfpmn5UIWIwgE2izQrKN"
            + "XKopByulpZxEUjQ0NgTqq/3VtdV+X50PjrrIwDL0z7nLQniRZEfmFqsNMOTChXHIP97V7y4FORkIiW39HB7amDcd/IdoXxdESTNtxr8Xn1hh8JB2g6ySjp"
            + "voeBB/FW5HZ0h2TaMfy3VdY21DoCHA2QXpWOpEvdtO3MziT5iHf0lpUUJKl9wkQdYSg7HW4Vsi/qAPHaHrS2G8pyHj6gIljTAIanlPfdVWzsRJGWlRpXBT"
            + "BIyGZyHUBj++QlOfNJeXBYwkhyPIn8tDG4lPgDL5rXGqWr+voJN5QfRqm0re8SEjg0FQ+oeOUnsHqflTQUTIOoTrGqv9gcb66upa/oHtwlrvhx+1q0O388"
            + "UDh0VQ7lJJeAUgTyzEpl2f+5y83PE8QFgmpZS7gzD5DMaZ+4sFtL/sdT6YEbwcUjnRzSFmM9x90OdnRfDXtcpyy+tgd5STyOKgbAbQ+jbkzyiPgWFkIith"
            + "YrZx0pVtkPU6PqetHlSY2nYgmaO9m6UNas5QngAoS6fV1FXX1jRW1/sa+frPhaUWzvyE9nEvdx54hS3msASeStYwpX1hQxfmCdWa49rqxrp6f7UvUM1fDx"
            + "fWfhFLDnxMDqwIYimElHZF6lReQ0/cLozzsLcyps/uiVJf08iUqG6or/XX1dQ3Bmoa6zlZFelYmy/SCeTwWpQrpuFO5Lx0UID90oEer90vHZ4cuuQJRgrD"
            + "TzTsM/fmBTo/FMS/GFKJSx3SVAzCcq0MY7HR889FK7fk2IdCY6C20ecL1NXlcYCwWMrXzRGaWhDk/T6kRqJKfzACLowDoT6jh+VEfCA5uilIJKcZq8wpBu"
            + "wC0R1ysoZv+Ohhx9urTNjoqwJWEmUhVCsNfEuu3kClRCtGvdyvgMV0GAQ1Qwbfo6NZ/dOCGCbUWyncpIThGHIXhkrPw4q2NOmOJPc0RhBfAsz4Al7FAQZl"
            + "tRRY1DbG8uSjXO4hQ2XW1gSqfQ0N9XWBmgaefZ6OpctyPqrP/fS8YIoReQ23EHRh7LgobeUjGh4TxGdESITemO1xm/zkw09BTA6Tti45zCO/S3YtQOJ+PH"
            + "F7K8DLIP9Qc2GsRrIzGWeaR74WEu0EaiILQKf+aBVNDYli7PVI4bZeODTWAlC9c7aDFgWpjmjE4kB5IYrLLaAvnqbWDgSxSEmyE/HcApLDQqzyyxOpmx3t"
            + "557XUt9rpBSE22B/XRrK5kFb2Uw+el7bxLq7NFTX1Nc1+Bu5b5rpWJsffEvQZw7zFCyTnfI9P/UaeVC9vHVxl5PCTOAbqADlpAhp/WqkGQ4zTUNZmukbvn"
            + "Bqo7NiFZQiouNvrG+sxsITaGgM1HHeozKwdhRz8vQgd7ms8ji6ybmLD7AodO9xYejp/H4ptXWLTvfFuDn3qfgaEIly8k8ZDOXiOK7fTbnT4z3YEn2qWcYO"
            + "ot1G2JSn9g407/MOSA8B6P3MHrfM0u0Cns/KLTZEGMAEcskVYqRtHOiX30V6dfAH/NX41liHjy4fz4mXjqU35qfP+uCMtjItiNXUL5M+pUAChTVuVZp6TN"
            + "1Ne17ZnqR1tCtSBxju5QZR+m/WEg8X7un3KnVF6VegncwgqEnxtImOZpPXJ6KIDsmtAb2PDMLJvtk4FeOuYxAXMpLcuWLkwtmspDYWUl+XPL/wGwSSXgK8"
            + "PCgLYzOQHLtFsUuBlgM0ixiEzQHksfNkP0TVToXHgsr0NCVitHag3x2L0/9HioTUbpgJC0GNo6ur1Pq5NrAhEg+87eAur3N1pa18FEaS7Cg6f6Ovocbvb2"
            + "jII+KOxdpc4Ys0mvokSl+UiOm54OxyF4o+fc5vaqsHhbjnyy5hEbVJaYYrdbpBdL/PHeg/FvWPMc+PDVtwanyB6kZfjT+PsCYX1gp4XtDOY4K4asgjFZl1"
            + "bHN0KhFeXm0a0l4g7XJQn70vUBuUIadBkZQwaWMJlbhhMVa33VF99Azt7+LPcyFrJiYHScBuhHhgMNTU3R7UBvb1xevcVZ9y6WTzt5YjkJu07jNcGmAwtw"
            + "tllb3YSW1Pk2ylxy1B3rgk0P0huVwf+9vJk0vS/yhnPkClyzNGwLLU1jAlf3YjOT2W2rwQpv9xlwyWsXEAVgDxCvlb4CIwFbq1GpWPVE5XRQtht+rURx+I"
            + "8O+KsgRdalSC6jvZ43T7fphPrcXcVZ28jNegVXUgGWIh1lPduv44XVgpofihtrmYexmeXUqIPKKTEi+q0sepRcfC6K4Y+KQvHhR1QpS19UhEDamRFimkWj"
            + "1gOKVhsuGd0hObi2h/Fn/52yJ0zcr2miSHuyJqN7Y4wCf6dJiLI6wKbi4L5qhcUmiS2scp+ZaGcvMzU1DFtzKvUJ8SxH9vNxiZ6cJQJbdyhxZGtaNJbWzC"
            + "26r8Zuv2cBDaOi6M0zoTa4OjQ1HqsxIS3/G5eJfGBFHRBTNRzvrRHQpY6Y2F2Ewkn64LL7lXtlg00s8TXzDUyOvWvJRyJpiakgcD2lBMDEusAxu5r1v6X3"
            + "fD95F0mFXI+CK1MY//xqpE/KhKv9xHI1gnX+gHF1XJybF8uriUh5l2NQp57dJh2ZjBVyx8XpqilC8zdKnQ8DUafiifHFrkt8lNUh5cWrAMLh+mU99XqvBf"
            + "qA2eaLErbWS+QEbLWdTZDxd19jPlX4/wHw8acJVOBzA0mRTpVKAN5QLRtVm6wp8+OyTI0UPKBdfB1YTrXOfm7AX+BNHW5DzxQynmDsBkwPnvEshQoLoU1N"
            + "fxqK9Lo75OgMZTYE424+71/vXfyM6Hru8Kk4WX/DiOYsdivHFiysBEPHvcJt0dnubNdBMRJeXg+jlWoI2xFUvq4zrU7qFMEXYqKMzWML3CLR/lrgZXaQdC"
            + "FPbKRl1u2dRaDApHq1xZyrcyHAX41hVSunyUupkRxJHWp3bBJTXZDBtMee7GvR7EujcHVTCc1xynW/FwTNv95HVqEycE2R17nHw8FcfjSp5zgOPRHKV+1k"
            + "8LifiAGMdNRxOU19rE1BI+WkSTy4n4rCDRxX1Ap3lz0DK8SdM/NDpQoJyUKzK9t9lXHYACQx2ApVQGya1u90IUf4+/uhW4wVnDVGpWnrTtY4/LLxKSGmGK"
            + "mRTP3U+5lUqFtCChqAEmmGmFvbOvD57qE/cFzXL54isIdTUw8UzX6Kmh1No3r08dQlMtTLJzl9ROL/M/dcq5CQMwxQGXlb1+LpD6qIMpdzkeErdz3t9uMF"
            + "E+mGam/cT0ZmpEkOLREtj4QGKbHhBNnXfdvXJfct42tVcDGtset7uKo+ONEsn3cx1rklFFuRU0Y10Yu0G0trqQWpwQYwXeRv3VgMRbwxbtG54fmU1qSFZ6"
            + "oCrpNoASHR9KTp/pYzeCXNdaZaUVekOzx6nMz5zjTxBnchB+GA+6X8SvDgu/tZWtk7UMvvRZw1ZxpR199UGMDRpUFfxB/lg6bgV87uNPmOD1dsMVKMEN3C"
            + "2EFSD5HX+CGDHtCqnQ0CHDz95pKCuleAzdXuuP0/gThhuSvURqfajggjAgysv+OunNuCNKgfo3mMQ2GbCLHQBl4PYaPV4LRP0bMFmAQTj0314LEnErgyVN"
            + "rGGrKNRsIn4rBuHdKnjwWsOWGyyGxteSEzPQ6VupWyDWK1ABJWuYHgFfY2j/QACaiUoEq+k5CIvyPfwJ8vZMKOuVYOp7mZ4Fs5PoQJRH/7CkQEl71rAVTT"
            + "KqLXlemoSX3JKW2JJavsGfIOdqp2JEuucm3gFQ6h9mUWzM24sUJyfKnQjlToHy0q3eJcH18OxxSvjIEP68r8NG3rPAOmY2wC5AiI7HRMmkUziV4xVXDSo0"
            + "E3cXoPKS9h4V6w0goYAO01kfW9FvLzwPnYuaFOZ6N6LD1qvRF+39F4+rbhpFioIqL77ZgjjxzfGYIK+Mdgx5tT+fSPNqv9Cx5n0qzASTO4PJ15aPvK9kFM"
            + "bGt9GWDo7CcMOcFRj5KEzIIrl5QtNPx+n2XdmEEkYqTnt3ENzDdJzSvnSK4u+FyU4gxTSMLvNvQMMmE0il6CaefJpFO4f64a3X2yEqgRUrrGE7+Cs5fiLI"
            + "MkRJe2po+h0Anfa7n+h22OuH4f4gCbYMQOUbLAC1K78sotGfoky63AeFqVvDlnX2U98fEMQVFmqKdIO71QFQf9L9OOlGt/FY2jKUzw31jipEqK1fwFKk46"
            + "z8h4HUxjz+PFc8+JoKRsw6AOr2+DooTsws3qRBuJyMq4OAvrmrXR2KQzuvgp3iql5HqF+ZFiS4MNIhRSFfmTVOhWb6e+r2Dp9bXqv9KPwUG3W9xJJuJYAv"
            + "uMJTTozgEGgr2wDnuhU7FeXEUlqlcBieegpw9P7IFto79lpDtvR1gu+Z9rgdtEdi"
            ;

    private static final String P1 = ""
            + "m24WRan1ojSBxV7osB1vo63/EIRy497KcTD0pXkXJgWhnZT66za7WXIKAjIoeskaXUEzk6mRSVHyJPA0v5HhZXgju5Zh5kQcEeJ4jxmEtX9n0PGYO9nD07"
            + "LJLRGjqhSwAgzC4uFTanta+3IviPLvkSJNkAq1x+kO2BrCnyAiFI12yOEOMDPLQZj0R6Op5QP8FSZB5SDdKM9AUpYh6lmQxQDxsE1+R/PfBJGgDkUKgyLk"
            + "AKixfHcFRY5W2HbrVMBSINawZXYOaVfXopgPUEFbiSllm1p5woTz391K3i6ItCRrI/26wXqPbpjTOuj0U2pvVRyPZg/Pk+nuRLiyqX++EMhca1e5acKqO0"
            + "lYO1yBkoQrzEJ/J5DpR0ftqSeG2tgU2lkXJviyU+0OKqBDn0FYJf3PUXwUf4IsAVaEIagYAR22Ao6vtYkxQShvU6HLCh2lunLrEWoMXNk3oHZFhV2YDsDu"
            + "FZe42UBTT56/IWJ9wnuBdj8/4/utKGa9UeRaleGMaBNgNTYe1dZHva8BajTExf+CZJ3B0J36meTq4n8KctSGlTcyGDBnjVuic49iE1DQXKXiikIKV8ezEL"
            + "sXefJkGX+CqErSwBHu8sggLFUfw1+Fi4ng0/KtBB6mb5naONN35n8KUfUuyLkvOQArEGqkgEy7CpiSLXj1WxSev5tBMcE5V/gTqKBVhxKORlReEUWKcSzj"
            + "jzNobk+U48rsSsfrWuc6aydmRLl+R5UeUJLscfvdR19cF0SAomq4HzJy7HG6j1c/ossHQU7Z/qCKdUw/6AG3EdRvM/mNJJ1+eBJGdqKmLSNxfWhtbKyj4U"
            + "JL3CwJ48XEFIYUI2eNw4eDsjnZmdGnzwvIaqsEM5FuGewk4wYxi6L9PBSolUxYChPfvQ/Kg7ARVh2TL6ntaZ8g+omS5+cy4E9jwO95ixVKWIBLeiCN9IBY"
            + "c1/DZaAmjYEaQRjolyJ4v70GehkwCCv8/VDb/CTKM69BnY/PgK9oDiqyAgE+B4H8Oah4YEw4KksKxAILsf23qZFpffRMHN8/odCXBxc+gdngVljP6HOxPJ"
            + "i78kKlU8165G7Q+2yPU1t17EZbOoE80B6EiBG3YTV8T7Mgzo35YEL7tISehkQJFlPJfQysBs9C6K3tdhrtHCaHdgSJmzHCNznRnWxsp352Icy1jXNfdgAO"
            + "9cCFuWJNlZUOhRMN3KG4w4GRMI+/nUoX5COyhinlu4Pa5qIAXayNJ/UIFAnsBtltb0nlOu/DgUPvjKBZ8PnLhbEqvXwkYW7Hg54/B7QZXYk6OQ+PFGE/Ph"
            + "qNZka8Fp8mWWmCvBH2OH12vNzAnyBmMzZhQlAGjj1O9+vqg7YpinrvioTbjJSZXAn11jid94UxyB1X4TgwKdwBtk+xxintiwv4e66gPzdBt9fovg7W625j"
            + "yrno0xNQOZcK7U4S1A6W/XEAVCle7yeXRgQwAkClYo/bJgCkVCoXyGB2vQbtdhtiHUJz2uqBGOlAIRUKc6ejVhjDsL53J0wOljGrKsd8cVXTx7bL9IE4pS"
            + "VDYMSgA6Czv/059bgqyA2phbw0gLYXg7Ce5gYLzoErXxSDUePHx60C5EsrA4QezpL7w14XA4qCtw2mXxwmWp8eE2POSdnFbmi/OgC6XRdn0cyiINuV6O8Q"
            + "2NDdBtgxX8mBQVFSt8HWzyG27TNW8rmLGVW6CGBQARvr2OOWhlkSptX5W0l5CztT6Tj1pV4+4s/zO2kzJ+ut2Z3vlpyYym0QVChThpTebFHg8pwtiqs45/"
            + "2mGKZXEF/uwY3pAJwqzbEDMQTc6PoDXY0cgBWm9pT6KkijmnZF6pfBsrr9TEreyph28SAK4XhOJTjk20ZYYUUnqZWLEh1Ez669IYW7pXBUBmvOWAi7eW8i"
            + "PqaPilJR910QW+VdKuR1tBG2zzEVf0If5gWxZdoVtS0CtwVkIVZx4A0U++FO+PHUpDF8u2BwJguxnixjJIzIVYPP4wpMPCcwC7E3BAlQi4vy5OcDAoh8TO"
            + "jQx1N0tKxf3KHRZZ+/4MSrcsmRDwjB8dVkp16UGBwf0B/JV5ud9lqvH24agCZaDQ1ZiTZ+LEIfmUag/01jY1bajR/ncW6VzaSXw/iO1K7I+GoNXV/TYPTk"
            + "Op/DNypt41Tf+ihMQf6mCNRSxh63epltoalPhXeUKZcB1BEBi8NHGIMZfT1AO9elrZ1WklwCiZNLwBSPer+kXc6LYbjVVPnqGgL++hpfXWN9g98fAI6trF"
            + "g7VkVbORFkMxh0NjYE6uoafPWYWl+Aw1M6li7T1ZW2uoAedgQxUAmp9Q2+2obqusa62rr6QD3MVgaWurLeLyRy3vUrVW6Z0Nfoq6mr8zfU+msCDQEfzEsG"
            + "1kkh/bnm7VFiSVBtwNfob8D/8/OlzYWlp+PGtLuUn7dJ66D/hfG9nI1p654/NzZL4WaIYnucbUWTHP3sNd0hFd9g+sCHRgtAX3cflrXlZe32268873URhv"
            + "sGOgDL4lhOxE+9JvutEm7jtelwYawu2McZ3To89JCSJ9wWJfwOfuSlCHqWHd4k4oPidGbuDyr9QTiqoT/oimrQjr563ly1U+kE40cYdwS6XEytxfTZb4Jo"
            + "9DqwNEMdW5cBS4m+uOn5q4txVtYEqhtrGwONPn8tdMvMiqWSvzaRuFvULh/RiSjNdt69A7auOZjXSlQ4oUOVm6DaJHTYquj+Tf+6L0pWmULaB4MB4CzELv"
            + "+Fnq4EmXupSepRoSuyA3Cov75Ea4+J+3ExDq0WqUUKKVBgNYOgW/fxEX9o9DBx+6k0TDzXT9Ek4T+vjXQ6gp4J0lB0L8e+p0am9N3PUHWwCr0Ot0nhKJik"
            + "6ADo+bu4klrzPIKzRQmpUOFWe5yKz9M3NPUVxSZKlIz1XOEx+r7IUKAyg3BaJ59+Raei1F4mJj2pn98Lv1amw6ySSd/R9GYiPoJmfgqSHxdUe6CrgDVMF2"
            + "NoS5wqrnCHGFdbGHc3GA+PgDdyCAr+sYaptGyeJKfPRJltOQSm49rjVoMSTPuYINZPSFZIQSGjKXK7CgW8ZQAtW+5aX7xCp8NoeE2YB8ow1vWQORdiAg32"
            + "jlPr54KsxltJgVvKOgA7Bi45OylMFS45HJThHpBBmTEbLlI3O8LIDKEupJDEN7BBTDrMylD8nBqZ1O++u5vFeL0aJqFdcjgffrqYsFCbn8TtrSCncS+mAc"
            + "oqosN0X8QPsYEnUqI6/P7HtOUe9TY21CjtxCnLbCOoCj2+QsffRamWJINdY6xhq3PAOtQzpkxVvKOcFlps8dmpfVHCriIqVCvCGraKLOwUUSeibCKhYrMF"
            + "LK5Ax63X6jn0ZUSYzioRXlOViCu+PDW/WXjCWbl0dosUDoL2jAOw0hFutMF5QSIFgrJR9wGwaBgEnf27ObRzmLqJeZ4YSl5IsIUCBjC5QVTjjJ/pg98FiR"
            + "0jl76Q5INvhSbA8qNNYMVTQJV0ywgzYoDKUr8Y1vYOwEpXGEzO7ghiQhp9HKGXIQdAxX9jPrU2IIjqJCHxqgy9yTEIS/2MaeujBYQJlztwXumG9acDsPTP"
            + "tHZ9Jlbv0E4lCr6LsrUAdgf12Log6h8Ld3MQFv5m9jq7v4ce7sSaekM4+oy7qgJfARkUVUTno6R399pnQUyJJtLPGjBA7XFK/skiOh5DU1t4O+jLHz0PDg"
            + "iTCvUhpRV0SzkQSx09JMdXhfHuK1HIQWiP26n32JAWpewj8TxJoBVtASj1H0egplSVinIIK2Fi3kOvKSzEuo4P6rdf3Y16PLx9hVUpTH61SHC5sgyc02B0"
            + "6UqcPQCxYA3bz3Nod1eUSkKyElIjbwH1wyCoCv0a0y7XtNVjAbYBcXq3wH1A3CDKwsVu6uRI//QBbYvinyImM9z2jEHYVnUBfc/KXaA/onK6zzEIq7fxSg"
            + "Fd58o8/4oCFe+mo1bDvNnk6DdB4vu726LRpn7AiLPGrWe5mPZju8INZP7Y9j+g9DprmM7uwRlJybzfE0RDYur81SDxfqaK7OhG6m5NlPcFQpsPJt3Hxlpr"
            + "Z7PCNPEjxPlh2p0dmVz6QFqteF/CjJAVgKkOMA/+5ySDeu3e81sIoasBJruB3aCJ+Bg6WBFngwZgKWdyfzDxWP9BKrCyxyahDhaYACMwh2OYDhGkJVAD01"
            + "zD3Dq2SZHbjXmBpKUOJr7O1X/qclcApQJl7VnDln+GuI5QPIbi+dcVpu6mcjLQCDPAJHwvjaQ2Vr3OrMc01cD7sibAth/IqCLhjZzUwPuypiaD5ofK24I1"
            + "sCzUMLJwMk9aLs3MiaDzamErsNaxArXrucTtD8+vx4QoWIZrmbzl0Ul0uoT2Z8WI+sTE1cFquq4u7VLjE0BP18FWVF2DsDWAMHX1sL1dzybu/0j+jAlyAy"
            + "akwbfLeuZ2uTSeut1DC7sCEQ+rw/pGJrNrDO0ciiMwDbBGbKh23Rkeh/AngiJvgG8LDb60CofknwULTBmnvRGe9kZn2vXvu6nNC33kI/4E8bMRAuHd2sjs"
            + "1uFrbAsmT7ZyF6/N8YKKfycafsgdwFEKNmCbvLHexUbsOnkST86tifH4QuiDj6pG5qiKr6PJZfLgknMVcpBftg5V75q4FetcGJORP/3nvxquxRVBLv9Nan"
            + "NQJR2+wSzNNJS1JlPoekPfn0hubQtysw7JITmsQJlqDMIygmbxh/aOC2itUYly5iAXDIJq2dlv2sA3cbqDdKths78ZlhrgqEuHWY8bq/qPOSxbpVFUz41U"
            + "IYXMe4zGIG0yobYV6mqRHUz5+vIef4n4QCL+jTiktj8LUspdkcIdSkiKGC0WAN7ScVayzHpyfT05MIjuvwgTnAalOdNROx0jtXeQuB2tdKg9lo5WKRxSVL"
            + "B9URrK0rwTqd0jFCOfMF0z5f6gAjbwYCH0wn/6lXR+G92oeJqD2gJmYtBherU/u0+uTQgTLoS3HjmJOY1SKMTplHI8VkBNlzILC2kmQsKafHC/EQtiNxzR"
            + "1ze9dW+G1AgnwoBB2JWv9KdFMTxaTYp5OCkRKFiRwVh3h1P9Yunf/48oaVQRtRtO92FKVmoXX1Lxr9bPhIhSkTE14LWBQVivtD+191/EqXPdrXYHlddNkR"
            + "7IsnMgVneJmeTD/b8aPxGhURaWc9ITqBssGZiGopwMDqPYBTo7+0dt+uCfBPHivY36qwHnqTXscHA6o8+PpHPgTTVBsylpBCCfhbhYmPv514fdxO2k9mML"
            + "xYa83uLdEbUtor42a+1HpfDbLlbTmqNOrRo3ysoSIg755NbUfxg/9KbaDmWjR+kAyKejVM3OzCanPY9jJELSobzuUHrcZ7T5cyec1Bp32m6PnqHZSXS0Vy"
            + "gH8UNtc7GUnPz1fs1X9+aVdrCFPk+ksRVxJVumMxVhMi1NlrT1A2278FRXg6cy80ICSZsj0CIxCJan1MZ8cu7MqyME4MhIUpFz82OPu1ZoZVM7L7SZS+kz"
            + "c9xs/X+tqH8Sz6YCAA=="
            ;

    private static volatile String cached;

    /** 解压出完整 YAML 文本；失败返回空串（调用方必须容忍）。 */
    static synchronized String yaml() {
        String c = cached;
        if (c != null) return c;
        StringBuilder sb = new StringBuilder(24000);
        sb.append(P0);
        sb.append(P1);
        String out = "";
        try {
            // fix46：优先级反过来了 —— Gradle 单测默认 testOptions.unitTests.returnDefaultValues = true，
            // android.jar 里的桩方法**不抛异常而是返回 null**，于是 gz 为 null、后面 NPE 被吞，
            // 解出来空串 → 单测断言失败（CI 就是这么挂的）。JDK 的 java.util.Base64 先上，
            // 真机 API 26 以下没有它时再退回 android.util.Base64。
            byte[] gz = null;
            try {
                gz = java.util.Base64.getMimeDecoder().decode(sb.toString());
            } catch (Throwable noJdkBase64) {
                gz = null;
            }
            if (gz == null || gz.length == 0) {
                try {
                    gz = android.util.Base64.decode(sb.toString(), android.util.Base64.DEFAULT);
                } catch (Throwable ignored) {
                    gz = null;
                }
            }
            if (gz == null || gz.length == 0) {
                cached = "";
                return "";
            }
            java.util.zip.GZIPInputStream gin =
                    new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(gz));
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(256 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = gin.read(buf)) >= 0) bos.write(buf, 0, n);
            gin.close();
            out = bos.toString("UTF-8");
            if (out == null) out = "";
        } catch (Throwable ignored) {
        }
        cached = out;
        return out;
    }
}
