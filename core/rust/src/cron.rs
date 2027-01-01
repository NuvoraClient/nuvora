//! Five-field calendar expressions. No command or environment syntax.
use regex::Regex;
use std::{collections::HashSet, sync::LazyLock};

pub fn simple(value: &str) -> bool {
    static SIMPLE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"^([0-9]|[1-5][0-9]) (\*|[0-9]|1[0-9]|2[0-3]) \* \* (\*|[0-6](?:,[0-6]){0,6})$")
            .unwrap()
    });
    SIMPLE.is_match(value)
}

type Field = [bool; 60];
fn field(text: &str, lo: usize, hi: usize, names: &[&str]) -> Option<Field> {
    let number = |s: &str| {
        if let Some(i) = names.iter().position(|n| *n == s) {
            return Some(i + lo);
        }
        if s.len() > 2 || !s.bytes().all(|c| c.is_ascii_digit()) {
            return None;
        }
        s.parse::<usize>().ok().filter(|n| (lo..=hi).contains(n))
    };
    let mut values = [false; 60];
    let mut seen = HashSet::new();
    for item in text.split(',') {
        if !seen.insert(item) {
            return None;
        }
        let (range, step) = if let Some((left, right)) = item.split_once('/') {
            if right.len() > 2 || !right.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            (left, right.parse::<usize>().ok()?)
        } else {
            (item, 1)
        };
        if !(1..=hi - lo + 1).contains(&step) {
            return None;
        }
        let (start, end) = if range == "*" {
            (lo, hi)
        } else if let Some((a, b)) = range.split_once('-') {
            (number(a)?, number(b)?)
        } else {
            let n = number(range)?;
            (n, if item.contains('/') { hi } else { n })
        };
        if start > end {
            return None;
        }
        for n in (start..=end).step_by(step) {
            values[n] = true
        }
    }
    Some(values)
}

pub struct Cron {
    minutes: Field,
    hours: Field,
    days: Field,
    months: Field,
    week: Field,
    either: bool,
}
impl Cron {
    pub fn parse(text: &str) -> Option<Self> {
        if text.len() > 512
            || !text
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b"@*,/ \t-".contains(&b))
        {
            return None;
        }
        let upper = text.trim().to_ascii_uppercase();
        let expanded = match upper.as_str() {
            "@YEARLY" | "@ANNUALLY" => "0 0 1 1 *",
            "@MONTHLY" => "0 0 1 * *",
            "@WEEKLY" => "0 0 * * 0",
            "@DAILY" | "@MIDNIGHT" => "0 0 * * *",
            "@HOURLY" => "0 * * * *",
            other => other,
        };
        let [minute, hour, day, month, dow]: [&str; 5] = expanded
            .split_ascii_whitespace()
            .collect::<Vec<_>>()
            .try_into()
            .ok()?;
        let minutes = field(minute, 0, 59, &[])?;
        let hours = field(hour, 0, 23, &[])?;
        let days = field(day, 1, 31, &[])?;
        let months = field(
            month,
            1,
            12,
            &[
                "JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC",
            ],
        )?;
        let mut week = field(
            dow,
            0,
            7,
            &["SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT"],
        )?;
        week[0] |= week[7];
        let either = !day.starts_with('*') && !dow.starts_with('*');
        let lengths = [31, 29, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31];
        if !either
            && !lengths
                .iter()
                .enumerate()
                .any(|(i, &length)| months[i + 1] && days[1..=length].contains(&true))
        {
            return None;
        }
        Some(Self {
            minutes,
            hours,
            days,
            months,
            week,
            either,
        })
    }
    pub fn date(&self, month: u32, day: u32, dow: u32) -> bool {
        let d = self.days[day as usize];
        let w = self.week[dow as usize];
        self.months[month as usize] && if self.either { d || w } else { d && w }
    }
    pub fn time(&self, hour: u32, minute: u32) -> bool {
        self.hours[hour as usize] && self.minutes[minute as usize]
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn fields_are_bounded_and_cannot_run_commands() {
        for bad in [
            "0 0 31 FEB *",
            "*/0 * * * *",
            "0 0 * 2-1 *",
            "0 0 * * 1,1",
            "* * * * * id",
            "0 0 * * MON\n",
            "0 0 * * 9",
            "@reboot",
            "* * * * * *",
        ] {
            assert!(Cron::parse(bad).is_none(), "{bad}");
        }
        let cron = Cron::parse("0,30 8-18/2 1 JAN,MAR mon-fri").unwrap();
        assert!(cron.date(3, 1, 6) && cron.date(1, 6, 2) && !cron.date(3, 2, 6));
        assert!(cron.time(10, 30) && !cron.time(11, 30));
    }
}
