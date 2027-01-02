# Nocavo brand assets

The mark is an N bent from one cable and cut in the middle: no cable needed. The two halves are point-symmetric, a pair like the two eye views.

| Colour | Hex |
|---|---|
| Yellow | `#FFCB1F` |
| Ink | `#17181C` |
| Paper | `#F6F5F1` |

- `logo/`: mark, wordmark and lockup as SVG, in the three colours. Use ink on yellow or light grounds, yellow or paper on ink.
- `icon/`: app icon.
- `social/`: README banners and GitHub social preview.
- `store/`: store covers. Check the store's current size rules before submitting.
- `generate.js`: the source of everything here and of the Android vectors in `app/src/xr/res/`. Edit the geometry there and run `node generate.js <figtree-600.woff2>`. The tagline is set in [Figtree](https://fonts.google.com/specimen/Figtree) (OFL).
- `generate-strings.py`: rebuilds the in-app name in every language. Run it after merging upstream. Texts about GameNative accounts, support, subscriptions and privacy keep the original name.
